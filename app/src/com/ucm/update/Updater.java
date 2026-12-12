package com.ucm.update;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Optional;

/**
 * Downloads an update and installs it on exit.
 *
 * <p>The one thing this cannot do, and no updater on Windows can, is replace a running program.
 * Files that are open cannot be overwritten, and the app's own executable and runtime are the files
 * the installer needs to replace. So "install in the background" really means: fetch in the
 * background, then hand the job to something that outlives us. That is why there is a restart
 * prompt at the end rather than an update that simply happens - the restart is the mechanism, not a
 * courtesy. Every app that does this works the same way.
 *
 * <p>The handover is a batch file. It waits for this process to disappear, runs the installer, and
 * starts the app again. It has to be a separate process for the same reason the installer cannot
 * run inside this one.
 *
 * <p>Windows only, because the packaging is: {@code package.bat} builds an MSI and nothing else. On
 * anything else, and when running from a checkout rather than an installed copy, {@link
 * #canSelfUpdate()} is false and the caller falls back to opening the download in a browser.
 */
public final class Updater {

    private static final int BUFFER_BYTES = 64 * 1024;

    /** The installer is large, so it gets longer than the update check to arrive. */
    private static final int CONNECT_TIMEOUT_MS = 15_000, READ_TIMEOUT_MS = 60_000;

    /** Told how far along the download is, on the downloading thread. */
    @FunctionalInterface
    public interface Progress {
        /** {@code total} is -1 when the server did not say how big it is. */
        void at(long done, long total);
    }

    private Updater() {}

    /**
     * Whether this copy can install over itself.
     *
     * <p>Two conditions. Windows, because the installer is an MSI. And a launcher that is an {@code
     * .exe} rather than {@code java}, which is what separates an installed copy from a checkout
     * being run out of an IDE - pointing msiexec at a working tree would be a genuinely bad
     * afternoon.
     */
    public static boolean canSelfUpdate() {
        return System.getProperty("os.name", "").toLowerCase().contains("win")
                && launcher() != null;
    }

    /** The installed launcher exe, or null when this is not an installed copy. */
    private static Path launcher() {
        Optional<String> command = ProcessHandle.current().info().command();
        if (command.isEmpty()) {
            return null;
        }
        Path path = Path.of(command.get());
        String name = path.getFileName().toString().toLowerCase();
        // java.exe and javaw.exe mean a jar is being run directly. jpackage
        // names the launcher after the app, so anything else is the real thing.
        if (name.equals("java.exe") || name.equals("javaw.exe")) {
            return null;
        }
        return Files.isRegularFile(path) ? path : null;
    }

    /** Where downloads are staged. Beside the app's other state, not in TEMP. */
    private static Path stage() {
        String local = System.getenv("LOCALAPPDATA");
        Path root =
                local == null || local.isBlank()
                        ? Path.of(System.getProperty("user.home"), ".ucm")
                        : Path.of(local, "UltimateCacheManager");
        return root.resolve("updates");
    }

    /**
     * Fetches the installer, verifies it, and returns where it landed.
     *
     * <p>Call off the event thread.
     *
     * <p>Downloaded to a {@code .part} file and moved into place only once the hash matches, so a
     * half-finished download can never be mistaken for a finished one - which is exactly what an
     * interrupted update looks like on the next run otherwise.
     *
     * @return the installer, or null - {@link #problem()} says why
     */
    public static Path fetch(UpdateCheck.Release release, Progress progress) {
        problem = null;
        if (release == null || release.url == null || release.url.isBlank()) {
            problem = "The release did not say where to download it from";
            return null;
        }
        // The release's own file name, so the copy sitting in the updates
        // folder - and the one named in "run this by hand" if installing fails -
        // is recognisably the file people download.
        Path into = stage().resolve("UCM-" + safe(release.version) + "_setup.msi");
        Path part = into.resolveSibling(into.getFileName() + ".part");
        try {
            Files.createDirectories(into.getParent());
            // Already here and still good: a download interrupted at the
            // restart prompt should not be paid for twice.
            if (Files.isRegularFile(into) && matches(into, release.sha256) == null) {
                return into;
            }
            Files.deleteIfExists(part);
            HttpURLConnection connection = open(release.url);
            long total = connection.getContentLengthLong();
            try (InputStream in = connection.getInputStream();
                    OutputStream out = Files.newOutputStream(part)) {
                byte[] buffer = new byte[BUFFER_BYTES];
                long done = 0;
                int read;
                while ((read = in.read(buffer)) > 0) {
                    out.write(buffer, 0, read);
                    done += read;
                    if (progress != null) {
                        progress.at(done, total);
                    }
                    if (Thread.currentThread().isInterrupted()) {
                        problem = "The download was cancelled";
                        return null;
                    }
                }
            }
            String wrong = matches(part, release.sha256);
            if (wrong != null) {
                Files.deleteIfExists(part);
                problem = wrong;
                return null;
            }
            Files.move(part, into, StandardCopyOption.REPLACE_EXISTING);
            return into;
        } catch (IOException | RuntimeException e) {
            problem = "The download failed: " + e.getMessage();
            try {
                Files.deleteIfExists(part);
            } catch (IOException ignored) {
                // Leaving a .part behind is untidy, not harmful.
            }
            return null;
        }
    }

    /**
     * Installs on exit and quits.
     *
     * <p>Never returns if it works: the last thing it does is stop the JVM, so that the files the
     * installer wants are no longer held open. Anything the caller still needed to do - saving,
     * asking - has to have happened first.
     *
     * @return false when the handover could not be started, in which case nothing has happened and
     *     the app is still running
     */
    public static boolean installAndRestart(Path installer) {
        problem = null;
        Path exe = launcher();
        if (exe == null) {
            problem = "This copy was not installed, so it cannot update itself";
            return false;
        }
        if (installer == null || !Files.isRegularFile(installer)) {
            problem = "The downloaded installer is no longer there";
            return false;
        }
        try {
            Path script = stage().resolve("apply-update.cmd");
            Files.writeString(
                    script,
                    script(ProcessHandle.current().pid(), installer, exe),
                    StandardCharsets.UTF_8);
            // Detached, and deliberately not inheriting our streams: it has to
            // outlive this process by design, so it must not be a child that
            // dies with it or writes into a console that has gone.
            new ProcessBuilder(
                            "cmd.exe", "/c", "start", "\"UCM update\"", "/min", script.toString())
                    .directory(stage().toFile())
                    .start();
        } catch (IOException | RuntimeException e) {
            problem = "Could not start the installer: " + e.getMessage();
            return false;
        }
        // Everything from here is the script's job.
        System.exit(0);
        return true;
    }

    /**
     * The handover script.
     *
     * <p>{@code /qb} rather than {@code /qn}: a basic progress bar, no questions. Fully silent is
     * tidier right up to the first time it fails, and then it is an update that did nothing with no
     * way to find out why. The install is per-user, so there is no UAC prompt to dodge.
     */
    private static String script(long pid, Path installer, Path exe) {
        return "@echo off\r\n"
                + "REM Written by Ultimate Cache Manager. Safe to delete.\r\n"
                + "REM Waits for the app to close, installs the update, starts it again.\r\n"
                + ":wait\r\n"
                + "tasklist /fi \"PID eq "
                + pid
                + "\" 2>nul | find \""
                + pid
                + "\" >nul\r\n"
                + "if not errorlevel 1 (\r\n"
                + "  timeout /t 1 /nobreak >nul\r\n"
                + "  goto wait\r\n"
                + ")\r\n"
                + "msiexec /i \""
                + installer
                + "\" /qb /norestart\r\n"
                + "if errorlevel 1 (\r\n"
                + "  echo The update could not be installed.\r\n"
                + "  echo Run this by hand instead:\r\n"
                + "  echo   "
                + installer
                + "\r\n"
                + "  pause\r\n"
                + ")\r\n"
                + "start \"\" \""
                + exe
                + "\"\r\n"
                + "del \"%~f0\"\r\n";
    }

    /** Null when the file's hash is right, otherwise what is wrong with it. */
    private static String matches(Path file, String expected) {
        if (expected == null || expected.isBlank()) {
            // Nothing published to check against. Older releases have no hash,
            // and refusing to update from them would strand exactly the people
            // most in need of an update.
            return null;
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream in = Files.newInputStream(file)) {
                byte[] buffer = new byte[BUFFER_BYTES];
                int read;
                while ((read = in.read(buffer)) > 0) {
                    digest.update(buffer, 0, read);
                }
            }
            String got = HexFormat.of().formatHex(digest.digest());
            return got.equalsIgnoreCase(expected.trim())
                    ? null
                    : "The download did not match the published checksum";
        } catch (Exception e) {
            return "The download could not be checked: " + e.getMessage();
        }
    }

    private static HttpURLConnection open(String url) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) URI.create(url).toURL().openConnection();
        connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
        connection.setReadTimeout(READ_TIMEOUT_MS);
        connection.setInstanceFollowRedirects(true);
        connection.setRequestProperty(
                "User-Agent", "UltimateCacheManager/" + com.ucm.Version.VERSION);
        return connection;
    }

    /** A version string that is safe as a filename. */
    private static String safe(String version) {
        return version == null ? "new" : version.replaceAll("[^0-9A-Za-z._-]", "_");
    }

    private static volatile String problem;

    /** Why the last {@link #fetch} or {@link #installAndRestart} failed. */
    public static String problem() {
        return problem;
    }
}
