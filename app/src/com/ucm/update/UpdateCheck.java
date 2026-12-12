package com.ucm.update;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;

/**
 * Asks whether a newer version of this app has been published.
 *
 * <p>One small json file over https, and nothing else. No account, no token, no telemetry going the
 * other way - the request carries a version string and a user agent, and the answer is three
 * fields. That matters because an update check is the classic place for a tool to start quietly
 * reporting on its users. The one other request the app makes is the usage count, which says
 * exactly what it sends (UsageCount).
 *
 * <h2>Failing quietly</h2>
 *
 * <p>Every failure here is silent. No network, a host that is down, a file that has been replaced
 * with html by a captive portal - none of it is the user's problem and none of it should interrupt
 * what they were doing. The only time a failure is spoken aloud is when the check was asked for by
 * hand, because then somebody is waiting for an answer.
 */
public final class UpdateCheck {

    /** Where the version file lives. */
    public static final String DEFAULT_URL = "https://updates.laddergoat.dev/ucm/latest.json";

    /**
     * Short, because nothing is waiting on this.
     *
     * <p>A slow or half-open connection must not hold the splash screen or the menu, so the whole
     * exchange is given a few seconds and then abandoned.
     */
    private static final int TIMEOUT_MS = 6000;

    /** A ceiling on what will be read, so a wrong url cannot pull down a film. */
    private static final int MAX_BYTES = 64 * 1024;

    private static final int BUFFER_BYTES = 4096;

    /** What the version file said. */
    public static final class Release {
        public final String version;
        public final String notes;
        public final String url;

        /**
         * The installer's SHA-256, or empty.
         *
         * <p>Guards against a download that arrived damaged or half-finished, which is the failure
         * the updater has to survive - it is about to run whatever it fetched. It is not
         * tamper-evidence: it travels in the same file, over the same connection, from the same
         * host as the download, so anything able to change one can change the other. Signing it
         * would be, with a key kept off the machine that builds releases.
         */
        public final String sha256;

        Release(String version, String notes, String url, String sha256) {
            this.version = version;
            this.notes = notes;
            this.url = url;
            this.sha256 = sha256 == null ? "" : sha256;
        }
    }

    private UpdateCheck() {}

    /**
     * Fetches the published version, or null when it cannot be had.
     *
     * <p>Call this off the event thread.
     *
     * <p>Deliberately the old {@code HttpURLConnection} rather than the newer {@code HttpClient}.
     * That one runs a selector thread and needs a loopback socket pair to talk to it, which some
     * locked-down machines refuse - it fails with "Unable to establish loopback connection" before
     * a packet leaves the box, on a machine whose browser is perfectly happy. This app ships to
     * whatever the user has, so it takes the api with fewer things that can be switched off
     * underneath it.
     */
    public static Release fetch(String url) {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) URI.create(url).toURL().openConnection();
            connection.setConnectTimeout(TIMEOUT_MS);
            connection.setReadTimeout(TIMEOUT_MS);
            connection.setRequestProperty(
                    "User-Agent", "UltimateCacheManager/" + com.ucm.Version.VERSION);
            connection.setRequestProperty("Accept", "application/json");
            if (connection.getResponseCode() != HttpURLConnection.HTTP_OK) {
                return null;
            }
            String body = read(connection);
            if (body == null) {
                return null;
            }
            String version = field(body, "version");
            if (version == null || version.isBlank()) {
                return null;
            }
            return new Release(
                    version.trim(),
                    field(body, "notes"),
                    field(body, "url"),
                    field(body, "sha256"));
        } catch (IOException | RuntimeException e) {
            // Silent on purpose - see the class comment.
            return null;
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    /**
     * The body, up to a limit.
     *
     * <p>Read in bounded chunks rather than in one gulp, so a url that turns out to point at
     * something enormous is abandoned rather than pulled into memory first and judged afterwards.
     */
    private static String read(HttpURLConnection connection) throws IOException {
        try (InputStream in = connection.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[BUFFER_BYTES];
            for (int n; (n = in.read(buffer)) > 0; ) {
                out.write(buffer, 0, n);
                if (out.size() > MAX_BYTES) {
                    return null;
                }
            }
            return out.toString(StandardCharsets.UTF_8);
        }
    }

    /**
     * One string field out of a flat json object.
     *
     * <p>Hand-read rather than parsed with a library, because the app carries no dependencies and
     * this is three fields of a file we publish ourselves. It handles what that file can contain -
     * quotes and backslashes escaped - and deliberately nothing else: no nesting, no arrays, no
     * numbers. Anything more elaborate arriving here means the url is wrong, and the right answer
     * to that is the null this returns.
     */
    static String field(String json, String name) {
        String key = "\"" + name + "\"";
        int at = json.indexOf(key);
        if (at < 0) {
            return null;
        }
        at = json.indexOf(':', at + key.length());
        if (at < 0) {
            return null;
        }
        at++;
        while (at < json.length() && Character.isWhitespace(json.charAt(at))) {
            at++;
        }
        if (at >= json.length() || json.charAt(at) != '"') {
            return null;
        }
        StringBuilder out = new StringBuilder();
        for (int i = at + 1; i < json.length(); i++) {
            char c = json.charAt(i);
            if (c == '\\' && i + 1 < json.length()) {
                char next = json.charAt(++i);
                out.append(
                        switch (next) {
                            case 'n' -> '\n';
                            case 't' -> '\t';
                            case 'r' -> '\r';
                            default -> next;
                        });
                continue;
            }
            if (c == '"') {
                return out.toString();
            }
            out.append(c);
        }
        return null;
    }

    /**
     * Whether {@code candidate} is a later version than {@code current}.
     *
     * <p>Compared piece by piece as numbers, not as text: "0.3.10" is newer than "0.3.9" and a
     * string comparison says the opposite. A piece that is not a number sorts as zero rather than
     * throwing, and a shorter version is padded - so 0.4 is newer than 0.3.9 and the same as 0.4.0.
     */
    public static boolean isNewer(String candidate, String current) {
        if (candidate == null || current == null) {
            return false;
        }
        String[] a = candidate.trim().split("\\.");
        String[] b = current.trim().split("\\.");
        for (int i = 0; i < Math.max(a.length, b.length); i++) {
            int left = i < a.length ? number(a[i]) : 0;
            int right = i < b.length ? number(b[i]) : 0;
            if (left != right) {
                return left > right;
            }
        }
        return false;
    }

    /** The leading digits of a version piece, so "1-beta" reads as 1. */
    private static int number(String piece) {
        int end = 0;
        while (end < piece.length() && Character.isDigit(piece.charAt(end))) {
            end++;
        }
        if (end == 0) {
            return 0;
        }
        try {
            return Integer.parseInt(piece.substring(0, end));
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
