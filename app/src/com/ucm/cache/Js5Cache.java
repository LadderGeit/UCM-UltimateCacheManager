package com.ucm.cache;

import java.io.Closeable;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A packed JS5 cache ({@code main_file_cache.dat2} and its {@code .idx} files), read and never
 * written: the files are opened read-only and mapped, so nothing here can change a server's cache
 * even by accident.
 *
 * <p>{@link PackedCache} answers one question about the map; this reads any group of any index,
 * with each index's reference table (group ids, checksums, versions, name hashes and file ids),
 * which is what a TOML view of a whole cache needs ({@code com.ucm.packed.PackedView}).
 *
 * <p>The reference table layout is OpenRS2's {@code Js5Index}: protocol, version (6+), flags, group
 * count, group id deltas, then per group the name hash (if named), checksum, uncompressed checksum
 * (flag 8), whirlpool digest (flag 2), lengths (flag 4), version, file count, file id deltas, file
 * name hashes (if named). Protocol 7 writes counts and deltas as big smarts.
 */
public final class Js5Cache implements Closeable {

    /** The data file, and the start of every index file's name (then the index number). */
    public static final String DATA_FILE = "main_file_cache.dat2";

    public static final String INDEX_FILE_PREFIX = "main_file_cache.idx";

    /** One sector of the data file, header included. */
    private static final int SECTOR = 520;

    /** An index file entry: the group's length and its first sector, three bytes each. */
    private static final int INDEX_ENTRY = 2 * CacheBytes.U24_BYTES;

    /**
     * Groups above this need a four-byte id in a sector's header. The header is the group id, the
     * chunk number (a short), the next sector (three bytes) and the index (a byte).
     */
    private static final int BIG_GROUP = CacheBytes.U16_MAX;

    /** Reference table protocols this reads; 6 added a version, 7 big smarts for counts. */
    private static final int OLDEST_PROTOCOL = 5;

    private static final int VERSIONED_PROTOCOL = 6;
    private static final int BIG_SMART_PROTOCOL = 7;

    /** Reference table flags: what each group carries besides its checksum and version. */
    private static final int NAMED = 1, WHIRLPOOL = 2, LENGTHS = 4, UNCOMPRESSED_CRC = 8;

    private static final int WHIRLPOOL_BYTES = 64;

    /** A group's compressed and uncompressed lengths. */
    private static final int LENGTHS_BYTES = 2 * Integer.BYTES;

    /** One group as the reference table describes it. */
    public static final class Group {
        public final int id;
        public final int nameHash;
        public final int crc;
        public final int version;
        public final int[] fileIds;

        Group(int id, int nameHash, int crc, int version, int[] fileIds) {
            this.id = id;
            this.nameHash = nameHash;
            this.crc = crc;
            this.version = version;
            this.fileIds = fileIds;
        }
    }

    /** One index's reference table: its groups in id order. */
    public static final class Table {
        public final int protocol;
        public final int version;
        public final boolean named;
        public final Map<Integer, Group> groups;

        Table(int protocol, int version, boolean named, Map<Integer, Group> groups) {
            this.protocol = protocol;
            this.version = version;
            this.named = named;
            this.groups = groups;
        }
    }

    private final Path dir;
    private final FileChannel dataChannel;
    private final MappedByteBuffer data;
    private final Map<Integer, ByteBuffer> indexes = new HashMap<>();
    private final Map<Integer, Table> tables = new HashMap<>();

    private Js5Cache(Path dir, FileChannel channel, MappedByteBuffer data) {
        this.dir = dir;
        this.dataChannel = channel;
        this.data = data;
    }

    /** Whether [dir] holds a packed cache. */
    public static boolean isCache(Path dir) {
        return dir != null
                && Files.isRegularFile(dir.resolve(DATA_FILE))
                && Files.isRegularFile(dir.resolve(INDEX_FILE_PREFIX + CacheIndex.REFERENCE));
    }

    public static Js5Cache open(Path dir) throws IOException {
        if (!isCache(dir)) throw new IOException("No packed cache in " + dir);
        FileChannel channel = FileChannel.open(dir.resolve(DATA_FILE), StandardOpenOption.READ);
        return new Js5Cache(
                dir, channel, channel.map(FileChannel.MapMode.READ_ONLY, 0, channel.size()));
    }

    public Path directory() {
        return dir;
    }

    @Override
    public void close() throws IOException {
        dataChannel.close();
    }

    private ByteBuffer index(int index) throws IOException {
        ByteBuffer known = indexes.get(index);
        if (known != null || indexes.containsKey(index)) return known;
        Path file = dir.resolve(INDEX_FILE_PREFIX + index);
        ByteBuffer buf =
                Files.isRegularFile(file) ? ByteBuffer.wrap(Files.readAllBytes(file)) : null;
        indexes.put(index, buf);
        return buf;
    }

    /**
     * A group exactly as stored: its container, compressed, version trailer included. Null when
     * absent.
     */
    public synchronized byte[] container(int index, int group) throws IOException {
        ByteBuffer idx = index(index);
        if (idx == null || (long) group * INDEX_ENTRY + INDEX_ENTRY > idx.limit()) return null;
        int at = group * INDEX_ENTRY;
        int length = CacheBytes.u24(idx, at);
        int sector = CacheBytes.u24(idx, at + CacheBytes.U24_BYTES);
        if (length <= 0 || sector <= 0) return null;
        byte[] out = new byte[length];
        boolean big = group > BIG_GROUP;
        int chunkAt = big ? Integer.BYTES : CacheBytes.SHORT_BYTES;
        int nextAt = chunkAt + CacheBytes.SHORT_BYTES;
        int ownerAt = nextAt + CacheBytes.U24_BYTES;
        int header = ownerAt + Byte.BYTES;
        int written = 0;
        for (int chunk = 0; written < length; chunk++) {
            long p = (long) sector * SECTOR;
            if (p + header > data.limit())
                throw new IOException(
                        "Group " + index + "/" + group + " points past the data file");
            int pos = (int) p;
            int id = big ? data.getInt(pos) : CacheBytes.u16(data, pos);
            int seen = CacheBytes.u16(data, pos + chunkAt);
            int next = CacheBytes.u24(data, pos + nextAt);
            int owner = Byte.toUnsignedInt(data.get(pos + ownerAt));
            if (id != group || seen != chunk || owner != index) {
                throw new IOException("Cache chain broken at group " + index + "/" + group);
            }
            int take = Math.min(SECTOR - header, length - written);
            data.get(pos + header, out, written, take);
            written += take;
            sector = next;
        }
        return out;
    }

    /** A group's data, decompressed. Null when absent. */
    public byte[] group(int index, int group) throws IOException {
        byte[] raw = container(index, group);
        return raw == null ? null : Container.payload(raw);
    }

    /** A group's files by file id, in the reference table's order. Null when absent. */
    public Map<Integer, byte[]> files(int index, int group) throws IOException {
        Group g = table(index).groups.get(group);
        byte[] payload = group(index, group);
        if (g == null || payload == null) return null;
        byte[][] split = Container.files(payload, g.fileIds.length);
        Map<Integer, byte[]> out = new LinkedHashMap<>();
        for (int i = 0; i < g.fileIds.length; i++) out.put(g.fileIds[i], split[i]);
        return out;
    }

    /** The reference table of [index]. An index with no table has no groups. */
    public synchronized Table table(int index) throws IOException {
        Table known = tables.get(index);
        if (known != null) return known;
        byte[] raw = group(CacheIndex.REFERENCE, index);
        Table t = raw == null ? new Table(0, 0, false, new LinkedHashMap<>()) : parse(raw);
        tables.put(index, t);
        return t;
    }

    private static Table parse(byte[] raw) throws IOException {
        ByteBuffer b = ByteBuffer.wrap(raw);
        int protocol = CacheBytes.u8(b);
        if (protocol < OLDEST_PROTOCOL || protocol > BIG_SMART_PROTOCOL)
            throw new IOException(
                    "Reference table protocol " + protocol + " is not one this reads");
        int version = protocol >= VERSIONED_PROTOCOL ? b.getInt() : 0;
        int flags = CacheBytes.u8(b);
        boolean named = (flags & NAMED) != 0,
                whirlpool = (flags & WHIRLPOOL) != 0,
                lengths = (flags & LENGTHS) != 0,
                uncompressedCrc = (flags & UNCOMPRESSED_CRC) != 0;
        boolean bigSmarts = protocol >= BIG_SMART_PROTOCOL;
        int count = count(b, bigSmarts);
        int[] ids = new int[count];
        for (int i = 0, last = 0; i < count; i++) ids[i] = last += count(b, bigSmarts);
        int[] names = new int[count];
        if (named) for (int i = 0; i < count; i++) names[i] = b.getInt();
        int[] crcs = new int[count];
        for (int i = 0; i < count; i++) crcs[i] = b.getInt();
        if (uncompressedCrc) CacheBytes.skip(b, Integer.BYTES * count);
        if (whirlpool) CacheBytes.skip(b, WHIRLPOOL_BYTES * count);
        if (lengths) CacheBytes.skip(b, LENGTHS_BYTES * count);
        int[] versions = new int[count];
        for (int i = 0; i < count; i++) versions[i] = b.getInt();
        int[][] files = new int[count][];
        for (int i = 0; i < count; i++) files[i] = new int[count(b, bigSmarts)];
        for (int i = 0; i < count; i++) {
            for (int f = 0, last = 0; f < files[i].length; f++)
                files[i][f] = last += count(b, bigSmarts);
        }
        // File name hashes follow when named; nothing here needs them.
        Map<Integer, Group> groups = new LinkedHashMap<>();
        for (int i = 0; i < count; i++)
            groups.put(ids[i], new Group(ids[i], names[i], crcs[i], versions[i], files[i]));
        return new Table(protocol, version, named, groups);
    }

    /** A count or id delta: a short, or from protocol 7 a big smart. */
    private static int count(ByteBuffer b, boolean bigSmarts) {
        return bigSmarts ? CacheBytes.bigSmart(b) : CacheBytes.u16(b);
    }
}
