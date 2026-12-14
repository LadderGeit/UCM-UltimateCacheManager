package com.ucm.cache;

import java.io.IOException;

/**
 * The wrapper every cache archive is stored in, and the group inside it.
 *
 * <p>Two layers that used to be written out wherever somebody needed them. They are the same two
 * layers whatever the archive holds - an area table, a login background, a config list - so they
 * live here rather than being copied into each reader with its own off-by-one.
 *
 * <h2>The container</h2>
 *
 * <p>One byte saying how it was compressed, then the compressed length. The two compressed kinds
 * carry the uncompressed length as well, which is why their body starts four bytes further in.
 *
 * <h2>The group</h2>
 *
 * <p>A group holding one file <em>is</em> that file, with nothing appended. More than one and the
 * sizes are written at the end, backwards: a trailing byte counts the chunks, and before it sits a
 * size delta per file per chunk. Reading those needs the file count, which the payload does not
 * carry - it comes from the index's own table, or from the {@code .meta} sidecar beside an unpacked
 * archive.
 */
public final class Container {

    private Container() {}

    /** The compression byte at the head of a container. */
    public static final int STORED = 0, BZIP2 = 1, GZIP = 2;

    /** The compression byte, then the compressed length. */
    private static final int HEADER = 1 + Integer.BYTES;

    /** A compressed container then gives the uncompressed length too. */
    private static final int COMPRESSED_HEADER = HEADER + Integer.BYTES;

    /** Each file's size in each chunk, in the table at the end of a group. */
    private static final int SIZE_BYTES = Integer.BYTES;

    /** Decompresses a container into its group payload. */
    public static byte[] payload(byte[] raw) throws IOException {
        if (raw == null || raw.length < HEADER) {
            throw new IOException("too short to be a container");
        }
        int kind = Byte.toUnsignedInt(raw[0]);
        int compressed = int32(raw, 1);
        // Checked against the compressed layout, less the length field a stored
        // container does not have.
        if (compressed < 0 || COMPRESSED_HEADER + compressed > raw.length + Integer.BYTES) {
            throw new IOException("container claims " + compressed + " bytes");
        }
        if (kind == STORED) {
            return java.util.Arrays.copyOfRange(raw, HEADER, HEADER + compressed);
        }
        int actual = int32(raw, HEADER);
        byte[] body =
                java.util.Arrays.copyOfRange(
                        raw, COMPRESSED_HEADER, COMPRESSED_HEADER + compressed);
        return switch (kind) {
            case BZIP2 -> Bzip2.decompress(body, actual);
            case GZIP -> gunzip(body, actual);
            default ->
                    throw new IOException("compression " + kind + " is not one this reader knows");
        };
    }

    private static byte[] gunzip(byte[] body, int actual) throws IOException {
        byte[] out = new byte[actual];
        try (java.io.InputStream in =
                new java.util.zip.GZIPInputStream(new java.io.ByteArrayInputStream(body))) {
            int read = 0;
            for (int n; read < actual && (n = in.read(out, read, actual - read)) > 0; ) {
                read += n;
            }
            return out;
        }
    }

    /**
     * Splits a group payload into its files.
     *
     * @param count how many files the archive's table says it holds
     */
    public static byte[][] files(byte[] payload, int count) throws IOException {
        if (payload == null || payload.length < 1) {
            throw new IOException("empty group");
        }
        if (count == 1) {
            // No size table at all: with one file there is nothing to divide,
            // so the group is the file. Trimming five bytes off the end here
            // took the closing bytes off a JPEG.
            return new byte[][] {payload};
        }
        int chunks = Byte.toUnsignedInt(payload[payload.length - 1]);
        int table = payload.length - 1 - chunks * count * SIZE_BYTES;
        if (chunks < 1 || table < 0) {
            throw new IOException("size table does not fit in the group");
        }
        int[][] sizes = new int[chunks][count];
        int[] total = new int[count];
        int at = table;
        for (int c = 0; c < chunks; c++) {
            int delta = 0;
            for (int f = 0; f < count; f++) {
                delta += int32(payload, at);
                at += SIZE_BYTES;
                sizes[c][f] = delta;
                total[f] += delta;
            }
        }
        byte[][] out = new byte[count][];
        int[] written = new int[count];
        for (int f = 0; f < count; f++) {
            if (total[f] < 0 || total[f] > payload.length) {
                throw new IOException("file " + f + " claims " + total[f] + " bytes");
            }
            out[f] = new byte[total[f]];
        }
        int read = 0;
        for (int c = 0; c < chunks; c++) {
            for (int f = 0; f < count; f++) {
                int take = sizes[c][f];
                if (take < 0 || read + take > table) {
                    throw new IOException("group data runs past its size table");
                }
                System.arraycopy(payload, read, out[f], written[f], take);
                written[f] += take;
                read += take;
            }
        }
        return out;
    }

    /**
     * How many files an unpacked archive holds, from its {@code .meta} sidecar.
     *
     * <p>The count is not in the payload and reading the sizes needs it first, so the rows in the
     * sidecar are counted rather than parsed.
     */
    public static int fileCount(java.nio.file.Path archive) throws IOException {
        java.nio.file.Path meta =
                archive.resolveSibling(archive.getFileName().toString().replace(".bin", ".meta"));
        if (!java.nio.file.Files.isRegularFile(meta)) {
            throw new IOException("no meta beside " + archive.getFileName());
        }
        int count = 0;
        for (String line :
                java.nio.file.Files.readAllLines(meta, java.nio.charset.StandardCharsets.UTF_8)) {
            if (line.trim().equals("[[files]]")) {
                count++;
            }
        }
        if (count == 0) {
            throw new IOException(archive.getFileName() + " lists no files");
        }
        return count;
    }

    /**
     * The id of each file an unpacked archive holds, in the order {@link #files} gives them, from
     * its {@code .meta} sidecar. They need not run 0, 1, 2: the objects archive of revision 241 has
     * 63,353 files and ids up to 65,084.
     */
    public static int[] fileIds(java.nio.file.Path archive) throws IOException {
        java.nio.file.Path meta =
                archive.resolveSibling(archive.getFileName().toString().replace(".bin", ".meta"));
        if (!java.nio.file.Files.isRegularFile(meta)) {
            throw new IOException("no meta beside " + archive.getFileName());
        }
        java.util.List<Integer> ids = new java.util.ArrayList<>();
        boolean inFile = false;
        for (String line :
                java.nio.file.Files.readAllLines(meta, java.nio.charset.StandardCharsets.UTF_8)) {
            String t = line.trim();
            if (t.startsWith("[")) {
                inFile = t.equals("[[files]]");
            } else if (inFile && t.matches("id\\s*=\\s*\\d+")) {
                ids.add(Integer.parseInt(t.substring(t.indexOf('=') + 1).trim()));
                inFile = false;
            }
        }
        if (ids.isEmpty()) {
            throw new IOException(archive.getFileName() + " lists no files");
        }
        return ids.stream().mapToInt(Integer::intValue).toArray();
    }

    /** The cache's own name hash: {@code h * 31 + c} over the whole string, as Java's is. */
    public static int hash(String name) {
        return name.hashCode();
    }

    static int int32(byte[] b, int at) {
        return CacheBytes.i32(b, at);
    }
}
