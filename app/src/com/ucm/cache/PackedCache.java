package com.ucm.cache;

import com.ucm.toml.RegionToml;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Reads the packed cache the server actually serves.
 *
 * <p>Everything else in this app edits the toml, which is the <em>source</em>. Between that source
 * and the game sit a packer and a client download, and a whole evening went into discovering that a
 * region had been pinned to a binary override so nothing edited in the toml ever reached the world.
 * The only way to answer "did my edit land" is to read what was actually packed, so that is what
 * this does.
 *
 * <p>Objects only. The location archive is a stream this can decode and check itself against; the
 * terrain archive is a different format that is not decoded here, and guessing at it would produce
 * confident wrong answers about heights.
 *
 * <p>Read through {@link Js5Cache}, so close it when done.
 */
public final class PackedCache implements Closeable {

    /** The index the maps live in. */
    public static final int MAPS = CacheIndex.MAPS;

    private final Js5Cache cache;
    private final File dir;

    private PackedCache(File dir, Js5Cache cache) {
        this.dir = dir;
        this.cache = cache;
    }

    @Override
    public void close() throws IOException {
        cache.close();
    }

    /**
     * Opens the cache in a directory, or returns null when there is none there.
     *
     * <p>Null rather than an exception: not having a packed cache beside the toml is an ordinary
     * state - plenty of caches are edited somewhere other than the machine that packs them - and it
     * is the caller's business to say so in its own words.
     */
    public static PackedCache open(File dir) throws IOException {
        if (dir == null) {
            return null;
        }
        if (!Js5Cache.isCache(dir.toPath())) {
            return null;
        }
        return new PackedCache(dir, Js5Cache.open(dir.toPath()));
    }

    /**
     * The packed cache belonging to a toml root, if there is one.
     *
     * <p>The toml root is {@code .../cache/toml}; the packed files sit beside it in {@code
     * .../cache}. Both are checked, so a layout that keeps them together still resolves.
     */
    public static File near(File tomlRoot) {
        if (tomlRoot == null) {
            return null;
        }
        for (File candidate : new File[] {tomlRoot, tomlRoot.getParentFile()}) {
            if (candidate != null && new File(candidate, Js5Cache.DATA_FILE).isFile()) {
                return candidate;
            }
        }
        return null;
    }

    public File directory() {
        return dir;
    }

    // --- names -----------------------------------------------------------

    /**
     * Every group in an index that carries a name, by name hash.
     *
     * <p>A list per hash, not one id: this cache has archives that share a name, and which of them
     * a client picks is then anyone's guess. Collapsing them here would hide exactly the problem
     * worth reporting.
     */
    public Map<Integer, List<Integer>> namesIn(int index) throws IOException {
        Js5Cache.Table table = cache.table(index);
        Map<Integer, List<Integer>> out = new LinkedHashMap<>();
        if (!table.named) {
            return out; // this index does not name its groups
        }
        for (Js5Cache.Group g : table.groups.values()) {
            out.computeIfAbsent(g.nameHash, k -> new ArrayList<>()).add(g.id);
        }
        return out;
    }

    /** The groups carrying a name, in the order the reference table lists them. */
    public List<Integer> groupsNamed(int index, String name) throws IOException {
        List<Integer> found = namesIn(index).get(hash(name));
        return found == null ? List.of() : found;
    }

    /** The cache's own name hash, which is Java's {@link String#hashCode}. */
    public static int hash(String name) {
        return name.hashCode();
    }

    // --- the map's objects -------------------------------------------------

    /** One object as the packed map holds it. */
    public static final class Placed {
        public final int id;
        public final int x;
        public final int y;
        public final int plane;
        public final int type;
        public final int rotation;

        Placed(int id, int x, int y, int plane, int type, int rotation) {
            this.id = id;
            this.x = x;
            this.y = y;
            this.plane = plane;
            this.type = type;
            this.rotation = rotation;
        }

        @Override
        public boolean equals(Object o) {
            if (!(o instanceof Placed)) {
                return false;
            }
            Placed p = (Placed) o;
            return id == p.id
                    && x == p.x
                    && y == p.y
                    && plane == p.plane
                    && type == p.type
                    && rotation == p.rotation;
        }

        @Override
        public int hashCode() {
            return Objects.hash(id, x, y, plane, type, rotation);
        }

        @Override
        public String toString() {
            return id
                    + " at "
                    + x
                    + ", "
                    + y
                    + " plane "
                    + plane
                    + "  ·  type "
                    + type
                    + " rot "
                    + rotation;
        }
    }

    /** What one location archive holds, and whether it was read cleanly. */
    public static final class Locations {
        public final List<Placed> objects;

        /**
         * Whether the decode finished exactly at the end of the payload.
         *
         * <p>The one thing that separates a right answer from a plausible one. Every wrong decode
         * still yields in-range coordinates, because the coordinates are masked out of whatever
         * bits it happened to read - so a list that looks reasonable proves nothing and this flag
         * does.
         */
        public final boolean clean;

        Locations(List<Placed> objects, boolean clean) {
            this.objects = objects;
            this.clean = clean;
        }
    }

    /** Decodes a location archive - the {@code l} group of a region. */
    public Locations locations(int group) throws IOException {
        byte[] payload = cache.group(MAPS, group);
        if (payload == null) {
            return new Locations(List.of(), false);
        }
        int[] p = {0};
        List<Placed> out = new ArrayList<>();
        int id = -1;
        while (true) {
            int step = MapFormat.chainedSmart(payload, p);
            if (step == MapFormat.LOCATIONS_END) {
                break;
            }
            id += step;
            int position = 0;
            while (true) {
                int move = MapFormat.smart(payload, p);
                if (move == MapFormat.LOCATIONS_END) {
                    break;
                }
                position += move - 1;
                int attributes = Byte.toUnsignedInt(payload[p[0]++]);
                out.add(
                        new Placed(
                                id,
                                MapFormat.tileX(position),
                                MapFormat.tileY(position),
                                MapFormat.tilePlane(position),
                                MapFormat.type(attributes),
                                MapFormat.rotation(attributes)));
            }
        }
        return new Locations(out, p[0] == payload.length);
    }

    // --- comparing the two -------------------------------------------------

    /** What a region's toml and the packed cache disagree about. */
    public static final class Report {
        public final String name;
        public final List<Integer> groups = new ArrayList<>();
        public int tomlObjects;
        public int cacheObjects;

        /** In the file but not in the cache: edits that never made it. */
        public final List<Placed> missing = new ArrayList<>();

        /** In the cache but not in the file: whatever the cache kept instead. */
        public final List<Placed> extra = new ArrayList<>();

        /** Set when the archive could not be decoded, so nothing else means anything. */
        public String unreadable;

        Report(String name) {
            this.name = name;
        }

        public boolean matches() {
            return unreadable == null && missing.isEmpty() && extra.isEmpty();
        }
    }

    /**
     * Compares a region's objects against the packed archive of the same name.
     *
     * <p>Reads whichever group the reference table names first, and records the rest, because two
     * archives under one name is a real state this cache gets into and the one a client picks
     * decides what the world looks like.
     */
    public Report verify(int regionX, int regionY, RegionToml region) throws IOException {
        Report report = new Report("l" + regionX + "_" + regionY);
        report.groups.addAll(groupsNamed(MAPS, report.name));
        if (report.groups.isEmpty()) {
            report.unreadable = "the cache has no archive named " + report.name;
            return report;
        }
        Locations packed;
        try {
            packed = locations(report.groups.get(0));
        } catch (IOException e) {
            report.unreadable = e.getMessage();
            return report;
        }
        if (!packed.clean) {
            report.unreadable =
                    "archive "
                            + report.groups.get(0)
                            + " did not decode as a location stream - it may be encrypted";
            return report;
        }

        List<Placed> mine = objectsOf(region);
        report.tomlObjects = mine.size();
        report.cacheObjects = packed.objects.size();

        // Multisets, because a region legitimately holds the same object twice
        // and "one of these two is missing" is a different answer from "both
        // are there". Counted rather than set-subtracted for that reason.
        Map<Placed, Integer> cache = counts(packed.objects);
        for (Placed p : mine) {
            Integer left = cache.get(p);
            if (left == null || left == 0) {
                report.missing.add(p);
            } else {
                cache.put(p, left - 1);
            }
        }
        Map<Placed, Integer> ours = counts(mine);
        for (Placed p : packed.objects) {
            Integer left = ours.get(p);
            if (left == null || left == 0) {
                report.extra.add(p);
            } else {
                ours.put(p, left - 1);
            }
        }
        return report;
    }

    /** A region's objects, in the same shape the packed archive yields. */
    public static List<Placed> objectsOf(RegionToml region) {
        List<Placed> out = new ArrayList<>();
        for (int z = 0; z < RegionToml.PLANES; z++) {
            for (int x = 0; x < RegionToml.SIZE; x++) {
                for (int y = 0; y < RegionToml.SIZE; y++) {
                    RegionToml.Tile tile = region.peek(x, y, z);
                    if (tile == null) {
                        continue;
                    }
                    for (RegionToml.Loc loc : tile.objects) {
                        out.add(new Placed(loc.id, x, y, z, loc.type(), loc.rotation()));
                    }
                }
            }
        }
        return out;
    }

    private static Map<Placed, Integer> counts(List<Placed> all) {
        Map<Placed, Integer> out = new LinkedHashMap<>();
        for (Placed p : all) {
            out.merge(p, 1, Integer::sum);
        }
        return out;
    }

    /** Every index the cache has a table for, for a caller that wants to look. */
    public Set<Integer> indexes() {
        Set<Integer> out = new LinkedHashSet<>();
        String[] names = dir.list();
        if (names == null) {
            return out;
        }
        for (String name : names) {
            if (name.startsWith(Js5Cache.INDEX_FILE_PREFIX)) {
                try {
                    out.add(Integer.parseInt(name.substring(Js5Cache.INDEX_FILE_PREFIX.length())));
                } catch (NumberFormatException ignored) {
                    // not an index file after all
                }
            }
        }
        return out;
    }
}
