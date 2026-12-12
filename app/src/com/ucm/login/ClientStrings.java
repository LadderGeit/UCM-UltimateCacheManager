package com.ucm.login;

import com.ucm.cache.CacheBytes;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * Rewrites the words the game client draws on its login screen.
 *
 * <p>Everything else this editor touches is cache data, which the server owns and repacks. The
 * login screen's <em>text</em> is not: it is string constants compiled into the client jar, so
 * changing it means editing that jar. This does the edit, and nothing else - it does not build or
 * deploy anything.
 *
 * <h2>Why this is safe to do at all</h2>
 *
 * <p>A string lives in a class file's constant pool as {@code {u1 tag, u2 length, bytes[length]}}.
 * Every reference into a constant pool is an <em>index</em>, never a byte offset, and the pool sits
 * outside any {@code attribute_length} - so an entry can be replaced with a longer or shorter one
 * as long as the pool is rebuilt properly. That is the whole trick, and it is why this needs no
 * bytecode library.
 *
 * <h2>What it refuses to assume</h2>
 *
 * <p>Which class holds the strings. It happens to be one class in the client this was written
 * against, but an update reshuffles the obfuscated names, so every class is searched rather than
 * one being named. A string found in more than one class, or more than once in a class, is reported
 * rather than silently replaced everywhere - a constant used as a label <em>and</em> as a protocol
 * token would otherwise be changed in both places.
 */
public final class ClientStrings {

    private ClientStrings() {}

    /** Constant pool tags, as the class file format (JVMS 4.4) numbers them. */
    private static final class Tag {
        static final int UTF8 = 1;
        static final int INTEGER = 3;
        static final int FLOAT = 4;
        static final int LONG = 5;
        static final int DOUBLE = 6;
        static final int CLASS = 7;
        static final int STRING = 8;
        static final int FIELD_REF = 9;
        static final int METHOD_REF = 10;
        static final int INTERFACE_METHOD_REF = 11;
        static final int NAME_AND_TYPE = 12;
        static final int METHOD_HANDLE = 15;
        static final int METHOD_TYPE = 16;
        static final int DYNAMIC = 17;
        static final int INVOKE_DYNAMIC = 18;
        static final int MODULE = 19;
        static final int PACKAGE = 20;

        private Tag() {}
    }

    /** Constant pool tags whose payload is a fixed size, tag byte excluded. */
    private static final Map<Integer, Integer> FIXED =
            Map.ofEntries(
                    Map.entry(Tag.INTEGER, Integer.BYTES),
                    Map.entry(Tag.FLOAT, Float.BYTES),
                    Map.entry(Tag.LONG, Long.BYTES),
                    Map.entry(Tag.DOUBLE, Double.BYTES),
                    Map.entry(Tag.CLASS, Short.BYTES),
                    Map.entry(Tag.STRING, Short.BYTES),
                    Map.entry(Tag.FIELD_REF, 2 * Short.BYTES),
                    Map.entry(Tag.METHOD_REF, 2 * Short.BYTES),
                    Map.entry(Tag.INTERFACE_METHOD_REF, 2 * Short.BYTES),
                    Map.entry(Tag.NAME_AND_TYPE, 2 * Short.BYTES),
                    Map.entry(Tag.METHOD_HANDLE, Byte.BYTES + Short.BYTES),
                    Map.entry(Tag.METHOD_TYPE, Short.BYTES),
                    Map.entry(Tag.DYNAMIC, 2 * Short.BYTES),
                    Map.entry(Tag.INVOKE_DYNAMIC, 2 * Short.BYTES),
                    Map.entry(Tag.MODULE, Short.BYTES),
                    Map.entry(Tag.PACKAGE, Short.BYTES));

    /** Every class file starts with this. */
    private static final int MAGIC = 0xCAFEBABE;

    /** The magic, the minor and major versions, then the constant pool's count. */
    private static final int POOL_COUNT_AT = Integer.BYTES + 2 * Short.BYTES;

    private static final int POOL_START = POOL_COUNT_AT + Short.BYTES;

    /** A UTF8 entry's header: its tag and its length. */
    private static final int UTF8_HEADER = Byte.BYTES + Short.BYTES;

    /** What a search turned up for one string. */
    public static final class Found {
        public final String text;

        /** Class file names holding it, and how many entries each holds. */
        public final Map<String, Integer> inClasses = new LinkedHashMap<>();

        Found(String text) {
            this.text = text;
        }

        public int total() {
            int n = 0;
            for (int c : inClasses.values()) {
                n += c;
            }
            return n;
        }

        /** More than one home, or more than one entry: worth saying out loud. */
        public boolean ambiguous() {
            return total() > 1;
        }

        public String where() {
            return String.join(", ", inClasses.keySet());
        }
    }

    /** What an apply did, for reporting rather than guessing. */
    public static final class Report {
        public final Map<String, Integer> replaced = new LinkedHashMap<>();
        public final List<String> notFound = new ArrayList<>();
        public Path backup;
        public int entriesCopied;

        public int total() {
            int n = 0;
            for (int c : replaced.values()) {
                n += c;
            }
            return n;
        }
    }

    /** Whether a file looks like the client jar rather than something else. */
    public static boolean looksLikeClient(Path jar) {
        if (jar == null || !Files.isRegularFile(jar)) {
            return false;
        }
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            return zip.getEntry("client.class") != null
                    || zip.stream().anyMatch(e -> e.getName().endsWith(".class"));
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * Where each string lives, before anything is written.
     *
     * <p>Separate from {@link #apply} on purpose: the point of a patch dialog is to say what is
     * about to happen, and it cannot do that if finding out and doing it are the same call.
     */
    public static Map<String, Found> find(Path jar, List<String> wanted) throws IOException {
        Map<String, Found> out = new LinkedHashMap<>();
        for (String text : wanted) {
            out.put(text, new Found(text));
        }
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            for (ZipEntry entry : java.util.Collections.list(zip.entries())) {
                if (!entry.getName().endsWith(".class")) {
                    continue;
                }
                byte[] data;
                try (InputStream in = zip.getInputStream(entry)) {
                    data = in.readAllBytes();
                }
                Map<String, Integer> counts = countStrings(data, out.keySet());
                for (Map.Entry<String, Integer> e : counts.entrySet()) {
                    out.get(e.getKey()).inClasses.put(entry.getName(), e.getValue());
                }
            }
        }
        return out;
    }

    /**
     * Writes a patched jar in place, keeping the original beside it.
     *
     * <p>The backup is not optional and not a setting. This edits a file the client will not start
     * without, the original cannot be regenerated from anything in the repo, and an editor that can
     * break that with one wrong click and no way back is not one worth shipping.
     *
     * @param replacements old text to new text
     * @return what was actually changed
     */
    public static Report apply(Path jar, Map<String, String> replacements) throws IOException {
        Report report = new Report();
        if (replacements.isEmpty()) {
            return report;
        }
        report.backup = backupFor(jar);
        Files.copy(jar, report.backup, StandardCopyOption.COPY_ATTRIBUTES);

        // Written beside the original and moved into place at the end, so an
        // error halfway through leaves the client jar untouched rather than
        // truncated.
        Path staged = jar.resolveSibling(jar.getFileName() + ".patching");
        try (ZipFile zip = new ZipFile(jar.toFile());
                ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(staged))) {
            for (ZipEntry entry : java.util.Collections.list(zip.entries())) {
                byte[] data;
                try (InputStream in = zip.getInputStream(entry)) {
                    data = in.readAllBytes();
                }
                if (entry.getName().endsWith(".class")) {
                    byte[] patched = rewrite(data, replacements, report);
                    if (patched != null) {
                        data = patched;
                    }
                }
                writeEntry(out, entry, data);
                report.entriesCopied++;
            }
        } catch (IOException | RuntimeException e) {
            Files.deleteIfExists(staged);
            throw e;
        }
        Files.move(staged, jar, StandardCopyOption.REPLACE_EXISTING);

        for (String from : replacements.keySet()) {
            if (!report.replaced.containsKey(from)) {
                report.notFound.add(from);
            }
        }
        return report;
    }

    /** A backup name that does not overwrite an earlier one. */
    private static Path backupFor(Path jar) {
        String stamp =
                new java.text.SimpleDateFormat("yyyyMMdd-HHmmss").format(new java.util.Date());
        return jar.resolveSibling(jar.getFileName() + ".backup-" + stamp);
    }

    /**
     * Copies one entry, keeping how it was stored.
     *
     * <p>A stored entry carries its own size and checksum and the writer checks them, so those are
     * recomputed from the bytes actually being written rather than copied from the entry being
     * replaced.
     */
    private static void writeEntry(ZipOutputStream out, ZipEntry from, byte[] data)
            throws IOException {
        ZipEntry entry = new ZipEntry(from.getName());
        entry.setMethod(from.getMethod());
        entry.setTime(from.getTime());
        if (from.getMethod() == ZipEntry.STORED) {
            CRC32 crc = new CRC32();
            crc.update(data);
            entry.setSize(data.length);
            entry.setCompressedSize(data.length);
            entry.setCrc(crc.getValue());
        }
        out.putNextEntry(entry);
        out.write(data);
        out.closeEntry();
    }

    /** How many pool entries in one class hold each of the wanted strings. */
    private static Map<String, Integer> countStrings(byte[] data, java.util.Set<String> wanted) {
        Map<String, Integer> out = new LinkedHashMap<>();
        walk(
                data,
                (text, at, length) -> {
                    if (wanted.contains(text)) {
                        out.merge(text, 1, Integer::sum);
                    }
                    return null;
                });
        return out;
    }

    /**
     * Rebuilds a class with its strings replaced, or null when none matched.
     *
     * <p>Null rather than the original bytes so the caller can tell "nothing to do here" from
     * "rewritten and came out the same", and so an untouched class is copied through rather than
     * round-tripped.
     */
    private static byte[] rewrite(byte[] data, Map<String, String> replacements, Report report) {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(data.length);
        boolean[] changed = {false};
        int end =
                walk(
                        data,
                        (text, at, length) -> {
                            String to = replacements.get(text);
                            if (to == null) {
                                return null;
                            }
                            changed[0] = true;
                            report.replaced.merge(text, 1, Integer::sum);
                            return to;
                        },
                        out);
        if (!changed[0] || end < 0) {
            return null;
        }
        out.write(data, end, data.length - end);
        return out.toByteArray();
    }

    /** What to do with one string: return a replacement, or null to keep it. */
    private interface OnString {
        String at(String text, int offset, int length);
    }

    private static int walk(byte[] data, OnString onString) {
        return walk(data, onString, null);
    }

    /**
     * Walks a class file's constant pool.
     *
     * <p>Long and double take two slots each - a rule that exists only because of a decision made
     * in 1995 - and getting it wrong desynchronises the whole pool, so it is the one thing here
     * worth reading twice.
     *
     * @return the offset just past the pool, or -1 when the file is not a class
     */
    private static int walk(byte[] data, OnString onString, java.io.ByteArrayOutputStream copy) {
        if (data.length < POOL_START || CacheBytes.i32(data, 0) != MAGIC) {
            return -1;
        }
        int count = CacheBytes.u16(data, POOL_COUNT_AT);
        if (copy != null) {
            copy.write(data, 0, POOL_START);
        }
        int at = POOL_START;
        int slot = 1;
        while (slot < count) {
            if (at >= data.length) {
                return -1;
            }
            int tag = Byte.toUnsignedInt(data[at]);
            if (tag == Tag.UTF8) {
                int length = CacheBytes.u16(data, at + Byte.BYTES);
                String text = new String(data, at + UTF8_HEADER, length, StandardCharsets.UTF_8);
                String to = onString.at(text, at, length);
                if (copy != null) {
                    if (to == null) {
                        copy.write(data, at, UTF8_HEADER + length);
                    } else {
                        byte[] bytes = to.getBytes(StandardCharsets.UTF_8);
                        copy.write(Tag.UTF8);
                        copy.writeBytes(CacheBytes.u16Bytes(bytes.length));
                        copy.write(bytes, 0, bytes.length);
                    }
                }
                at += UTF8_HEADER + length;
            } else {
                Integer size = FIXED.get(tag);
                if (size == null) {
                    return -1; // a tag this does not know; stop rather than guess
                }
                if (copy != null) {
                    copy.write(data, at, Byte.BYTES + size);
                }
                at += Byte.BYTES + size;
            }
            slot += (tag == Tag.LONG || tag == Tag.DOUBLE) ? 2 : 1;
        }
        return at;
    }
}
