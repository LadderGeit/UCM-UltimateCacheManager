package com.ucm.packed;

import com.ucm.cache.CacheIndex;
import com.ucm.cache.Js5Cache;
import com.ucm.cache.MapFormat;
import com.ucm.toml.DatMaps;
import com.ucm.toml.RegionToml;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Saving a map square into a server's {@code customs/maps}, the folder the server packs into its
 * client cache at startup, over the vanilla cache.
 *
 * <p>The server owns this format; this follows it exactly (its {@code CustomMaps.kt}, read
 * 2026-11-28). A region's terrain and its objects may each come from one file only: a {@code .pack}
 * (RSPSi or TPK1, both halves of any number of regions) or a {@code .dat} / {@code .dat.gz} holding
 * one half, named from its region id (the objects half may use the id plus 2^24). Whether a {@code
 * .dat} is terrain or objects is read from its bytes. Two text files then edit the objects: {@code
 * object-removals.txt} takes objects out (from the custom objects, or from vanilla's when the
 * region has none) and {@code object-additions.txt} puts single objects in. A removal that matches
 * nothing, an addition already standing, or a half supplied twice stops the server.
 *
 * <p>So what is saved is not simply the region as edited. The objects the additions add are left
 * out, because the server adds them; the objects the removals take out are kept in, because the
 * server takes them out again and stops if there is nothing to take. Both text files are the
 * server's, hand-written and commented, and stay as they are, but for one thing: an object the
 * additions add that the edit moved, turned or took away takes its line along or out with it, the
 * rest of the file kept to the byte. Only a half that differs from what the game has now is
 * written, into the file that already holds it, so a region in a pack of several stays in that pack
 * and the pack's other regions keep their bytes. After writing, the folder is read again as the
 * server reads it and the region worked out as the server works it out; if that is not the region
 * as edited, every file is put back as it was and the save is refused.
 *
 * <p>UCM's map codec gives back the cache's exact bytes for every region of the revision 241 cache
 * but one (measured 2026-11-28, 2,952 of 2,953): 64_73's terrain has 9,564 bytes after its tiles
 * that UCM does not read, and that the server would not take as custom terrain either. Its terrain
 * is refused if changed; its objects save as any other region's.
 */
public final class CustomMaps {

    /** The offset some exporters add to a region id to name its objects file. */
    public static final int OBJECTS_NAME_OFFSET = 1 << 24;

    private static final int TPK1 = 0x54504B31;
    private static final int MAX_PACK_REGIONS = 4096;
    private static final int MAX_PART = 16 * 1024 * 1024;
    private static final int MAX_SHAPE = 22;
    private static final int MAX_COORD = MapFormat.TILES_PER_REGION - 1;
    private static final String REMOVALS = "object-removals.txt";

    /**
     * A removal line is id, x, z and level, optionally with shape and rotation; an addition line
     * always has all six.
     */
    private static final int REMOVAL_MIN_NUMBERS = 4;

    private static final int REMOVAL_MAX_NUMBERS = 6;
    private static final int ADDITION_NUMBERS = 6;

    /** Where each number sits on an addition or removal line. */
    private static final int ID_FIELD = 0,
            X_FIELD = 1,
            Z_FIELD = 2,
            LEVEL_FIELD = 3,
            SHAPE_FIELD = 4,
            ROTATION_FIELD = 5;

    private static final String ADDITIONS = "object-additions.txt";
    private static final Pattern LEADING_NUMBER = Pattern.compile("^(\\d+)\\s*(.*)$");

    /**
     * A save the server would not take, or that would not come out as edited. The message says why.
     */
    public static final class Refused extends RuntimeException {
        Refused(String message) {
            super(message);
        }
    }

    /** What a save did. */
    public static final class Result {
        /**
         * The files written, relative to the maps folder; empty when the region already matched the
         * game.
         */
        public final List<String> written;

        public final boolean terrain;
        public final boolean objects;

        /**
         * Objects that object-additions.txt adds and object-removals.txt removes, left to those
         * files.
         */
        public final int added;

        public final int removed;

        Result(List<String> written, boolean terrain, boolean objects, int added, int removed) {
            this.written = written;
            this.terrain = terrain;
            this.objects = objects;
            this.added = added;
            this.removed = removed;
        }
    }

    private CustomMaps() {}

    // --- where ------------------------------------------------------------------------------

    /**
     * The {@code customs/maps} folder of the server whose client cache [packedSource] is ({@code
     * <server>/.data/cache/client}), or null when [packedSource] is not a server's: a cache chosen
     * on its own has nowhere for edits to go.
     */
    public static Path folderFor(Path packedSource) {
        return ServerLayout.defaults(packedSource).customMaps();
    }

    /** The vanilla cache the server builds over, beside its client cache, or null. */
    public static Path vanillaFor(Path packedSource) {
        return ServerLayout.defaults(packedSource).vanillaCache();
    }

    // --- saving -----------------------------------------------------------------------------

    /**
     * Saves region [rx]_[ry] as [edited] into [folder] (customs/maps), over the vanilla cache at
     * [vanillaDir]. Throws {@link Refused} with a reason the user can act on; on any failure after
     * writing began, the files are as they were.
     */
    public static Result save(Path folder, Path vanillaDir, int rx, int ry, RegionToml edited)
            throws IOException {
        return save(folder, regionId -> vanilla(vanillaDir, regionId), rx, ry, edited);
    }

    /** A region's two vanilla streams, terrain and objects, either null when vanilla has none. */
    public interface Vanilla {
        byte[][] region(int regionId) throws IOException;
    }

    /** The same, with vanilla's regions from [vanillaSource] (tests give their own). */
    public static Result save(Path folder, Vanilla vanillaSource, int rx, int ry, RegionToml edited)
            throws IOException {
        int regionId = MapFormat.regionId(rx, ry);
        Loaded before = load(folder);
        byte[][] vanilla = vanillaSource.region(regionId);
        Half customTerrain = before.terrain.get(regionId),
                customObjects = before.objects.get(regionId);

        // The terrain: written only when it differs from what the game has now.
        byte[] baseTerrain = customTerrain != null ? customTerrain.data : vanilla[0];
        byte[] newTiles = DatMaps.encodeTerrain(edited, false);
        boolean writeTerrain =
                baseTerrain == null || !Arrays.equals(newTiles, tilesOf(baseTerrain));
        if (writeTerrain && baseTerrain != null && !roundTrips(baseTerrain)) {
            throw new Refused(
                    "Region "
                            + rx
                            + "_"
                            + ry
                            + "'s terrain has data after its tiles that UCM does not read ("
                            + (baseTerrain.length - tilesLength(baseTerrain))
                            + " bytes), and the server would not take it as a custom map either."
                            + " Its objects can be saved; undo the terrain changes first.");
        }

        // The objects: the edit, less what the text files do to it.
        List<Loc> wanted = decodeObjects(DatMaps.encodeObjects(edited));
        List<Loc> toSave = new ArrayList<>(wanted);
        List<Addition> additions = before.additionsFor(regionId);
        List<Removal> removals = before.removalsFor(regionId);
        byte[] baseObjectsBytes = customObjects != null ? customObjects.data : vanilla[1];
        List<Loc> baseObjects =
                baseObjectsBytes == null ? List.of() : decodeObjects(baseObjectsBytes);
        List<Addition> gone = new ArrayList<>();
        for (Addition a : additions) if (!toSave.remove(a.loc())) gone.add(a);
        Map<Integer, String> lineEdits = followAdditions(gone, toSave, baseObjects, regionId);
        for (Removal r : removals) {
            for (Loc l : toSave) {
                if (r.matches(regionId, l)) {
                    throw new Refused(
                            REMOVALS
                                    + " line "
                                    + r.line
                                    + " removes object "
                                    + r.id
                                    + " at "
                                    + r.x
                                    + ", "
                                    + r.z
                                    + " (level "
                                    + r.level
                                    + "), and this region now has one there, which the server would"
                                    + " take out. Remove that line from customs/maps/"
                                    + REMOVALS
                                    + ", or move the object, then save.");
                }
            }
        }
        int restored = 0;
        for (Loc l : baseObjects) {
            for (Removal r : removals) {
                if (r.matches(regionId, l)) {
                    toSave.add(l);
                    restored++;
                    break;
                }
            }
        }
        byte[] newObjects = encodeObjects(toSave);
        boolean writeObjects = baseObjectsBytes == null || !sameLocs(toSave, baseObjects);

        int kept =
                additions.size() - (int) lineEdits.values().stream().filter(l -> l == null).count();
        if (!writeTerrain && !writeObjects && lineEdits.isEmpty())
            return new Result(List.of(), false, false, kept, restored);

        // Where: the file that holds each half already, else a new one.
        byte[] newTerrain =
                Arrays.copyOf(newTiles, newTiles.length + 1); // revision 241's trailing 0
        Map<Path, byte[]> writes = new LinkedHashMap<>();
        if (!lineEdits.isEmpty()) {
            Path file = folder.resolve(ADDITIONS);
            writes.put(file, editLines(Files.readAllBytes(file), lineEdits));
        }
        Half pack =
                customTerrain != null && customTerrain.record != null
                        ? customTerrain
                        : customObjects != null && customObjects.record != null
                                ? customObjects
                                : null;
        if (!writeTerrain && !writeObjects) {
            // Only object-additions.txt changes.
        } else if (pack != null) {
            Record r = pack.record;
            byte[] t = writeTerrain ? newTerrain : r.terrain,
                    o = writeObjects ? newObjects : r.objects;
            writes.put(pack.file, rewritePack(pack.file, regionId, t, o));
        } else {
            String label = label(customTerrain, customObjects, rx, ry);
            if (writeTerrain && writeObjects && customTerrain == null && customObjects == null) {
                Path file = fresh(folder, regionId + " " + label + ".pack");
                writes.put(file, newPack(regionId, newTerrain, newObjects));
            } else {
                if (writeTerrain) {
                    Path file =
                            customTerrain != null
                                    ? customTerrain.file
                                    : fresh(folder, regionId + " " + label + ".dat");
                    writes.put(file, datBytes(file, newTerrain));
                }
                if (writeObjects) {
                    Path file =
                            customObjects != null
                                    ? customObjects.file
                                    : fresh(
                                            folder,
                                            (regionId + OBJECTS_NAME_OFFSET)
                                                    + " "
                                                    + label
                                                    + ".dat");
                    writes.put(file, datBytes(file, newObjects));
                }
            }
        }

        // Write, then read it all back as the server would; anything off and the old files go back.
        Map<Path, byte[]> old = new LinkedHashMap<>();
        for (Path p : writes.keySet()) old.put(p, Files.exists(p) ? Files.readAllBytes(p) : null);
        try {
            Files.createDirectories(folder);
            for (Map.Entry<Path, byte[]> w : writes.entrySet())
                Files.write(w.getKey(), w.getValue());
            Loaded after = load(folder);
            byte[] gameTerrain =
                    after.terrain.containsKey(regionId)
                            ? after.terrain.get(regionId).data
                            : vanilla[0];
            if (gameTerrain == null || !Arrays.equals(tilesOf(gameTerrain), newTiles)) {
                throw new Refused(
                        "Not saved: read back as the server reads it, "
                                + rx
                                + "_"
                                + ry
                                + "'s terrain came out different."
                                + " The files are as they were.");
            }
            List<Loc> game = after.gameObjects(regionId, vanilla[1]);
            if (!sameLocs(game, wanted)) {
                throw new Refused(
                        "Not saved: read back as the server reads it, "
                                + rx
                                + "_"
                                + ry
                                + "'s objects came out different."
                                + " The files are as they were.");
            }
        } catch (RuntimeException | IOException e) {
            for (Map.Entry<Path, byte[]> o : old.entrySet()) {
                if (o.getValue() == null) Files.deleteIfExists(o.getKey());
                else Files.write(o.getKey(), o.getValue());
            }
            throw e;
        }
        List<String> names = new ArrayList<>();
        for (Path p : writes.keySet())
            names.add(folder.relativize(p).toString().replace('\\', '/'));
        return new Result(names, writeTerrain, writeObjects, kept, restored);
    }

    private static byte[][] vanilla(Path vanillaDir, int regionId) throws IOException {
        if (vanillaDir == null)
            throw new Refused(
                    "The server's vanilla cache (.data/cache/vanilla) is not there, so UCM cannot"
                            + " tell what a custom map changes. Start the server once, then save.");
        try (Js5Cache cache = Js5Cache.open(vanillaDir)) {
            Map<Integer, byte[]> files = cache.files(CacheIndex.MAPS, regionId);
            return files == null
                    ? new byte[2][]
                    : new byte[][] {
                        files.get(CacheIndex.MAP_TERRAIN_FILE),
                        files.get(CacheIndex.MAP_OBJECTS_FILE)
                    };
        }
    }

    /** A name part for new files: the label of the region's other custom half, else its x_y. */
    private static String label(Half terrain, Half objects, int rx, int ry) {
        Half other = terrain != null ? terrain : objects;
        if (other != null) {
            Matcher m =
                    LEADING_NUMBER.matcher(stripMapExtension(other.file.getFileName().toString()));
            if (m.matches() && !m.group(2).isBlank()) return m.group(2).trim();
        }
        return rx + "_" + ry;
    }

    private static Path fresh(Path folder, String name) {
        Path p = folder.resolve(name);
        for (int n = 2; Files.exists(p); n++) {
            int dot = name.indexOf('.');
            p = folder.resolve(name.substring(0, dot) + " (" + n + ")" + name.substring(dot));
        }
        return p;
    }

    private static byte[] datBytes(Path file, byte[] data) throws IOException {
        if (!file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".gz")) return data;
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(bytes)) {
            gz.write(data);
        }
        return bytes.toByteArray();
    }

    // --- reading the folder, as the server does ---------------------------------------------

    /**
     * One region record of a pack, kept whole so a pack is rewritten with its other regions
     * untouched.
     */
    private static final class Record {
        int objectsId, terrainId, x, y, flags;
        byte[] objects, terrain;
    }

    /** Where one half of a region comes from. [record] is set when it is a pack's. */
    private static final class Half {
        final Path file;
        final byte[] data;
        final Record record;

        Half(Path file, byte[] data, Record record) {
            this.file = file;
            this.data = data;
            this.record = record;
        }
    }

    private static final class Loaded {
        final Map<Integer, Half> terrain = new HashMap<>();
        final Map<Integer, Half> objects = new HashMap<>();
        final List<Removal> removals = new ArrayList<>();
        final List<Addition> additions = new ArrayList<>();

        List<Addition> additionsFor(int regionId) {
            return additions.stream().filter(a -> a.regionId() == regionId).toList();
        }

        List<Removal> removalsFor(int regionId) {
            return removals.stream().filter(r -> r.regionId() == regionId).toList();
        }

        /**
         * The region's objects as the server packs them: the custom or vanilla ones, less removals,
         * plus additions.
         */
        List<Loc> gameObjects(int regionId, byte[] vanillaObjects) {
            Half custom = objects.get(regionId);
            byte[] base = custom != null ? custom.data : vanillaObjects;
            List<Loc> out = new ArrayList<>(base == null ? List.of() : decodeObjects(base));
            List<Removal> rs = removalsFor(regionId);
            out.removeIf(l -> rs.stream().anyMatch(r -> r.matches(regionId, l)));
            for (Addition a : additionsFor(regionId)) out.add(a.loc());
            return out;
        }
    }

    private static Loaded load(Path folder) throws IOException {
        Loaded out = new Loaded();
        if (!Files.isDirectory(folder)) return out;
        List<Path> files;
        try (Stream<Path> walk = Files.walk(folder)) {
            files = walk.filter(Files::isRegularFile).sorted().toList();
        }
        for (Path file : files) {
            String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
            if (name.endsWith(".pack")) {
                for (Record r : parsePack(file)) {
                    int regionId = MapFormat.regionIdOf(r.terrainId);
                    put(out.terrain, "terrain", regionId, new Half(file, r.terrain, r));
                    put(out.objects, "objects", regionId, new Half(file, r.objects, r));
                }
            } else if (name.endsWith(".dat") || name.endsWith(".dat.gz")) {
                byte[] data = readDat(file);
                Matcher m = LEADING_NUMBER.matcher(file.getFileName().toString());
                if (!m.matches())
                    throw new Refused(
                            "customs/maps/"
                                    + file.getFileName()
                                    + ": a map file's name must start with its region id");
                int regionId = MapFormat.regionIdOf(Long.parseLong(m.group(1)));
                boolean terrain = terrainLength(data) == data.length,
                        objects = objectsLength(data) == data.length;
                if (terrain && !objects)
                    put(out.terrain, "terrain", regionId, new Half(file, data, null));
                else if (objects && !terrain)
                    put(out.objects, "objects", regionId, new Half(file, data, null));
                else
                    throw new Refused(
                            "customs/maps/"
                                    + file.getFileName()
                                    + " is neither a whole terrain nor a whole objects file");
            }
        }
        readRemovals(folder.resolve(REMOVALS), out.removals);
        readAdditions(folder.resolve(ADDITIONS), out.additions);
        return out;
    }

    private static void put(Map<Integer, Half> into, String what, int regionId, Half half) {
        Half first = into.putIfAbsent(regionId, half);
        if (first != null) {
            throw new Refused(
                    "Region "
                            + MapFormat.regionX(regionId)
                            + "_"
                            + MapFormat.regionY(regionId)
                            + "'s "
                            + what
                            + " is in customs/maps twice: "
                            + first.file.getFileName()
                            + " and "
                            + half.file.getFileName()
                            + ". The server stops on that; remove one first.");
        }
    }

    private static byte[] readDat(Path file) throws IOException {
        if (!file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".gz"))
            return Files.readAllBytes(file);
        try (GZIPInputStream in =
                new GZIPInputStream(new ByteArrayInputStream(Files.readAllBytes(file)))) {
            return in.readAllBytes();
        }
    }

    private static String stripMapExtension(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        for (String ext : new String[] {".dat.gz", ".dat", ".pack"}) {
            if (lower.endsWith(ext)) return name.substring(0, name.length() - ext.length());
        }
        return name;
    }

    // --- packs ------------------------------------------------------------------------------

    private static List<Record> parsePack(Path file) throws IOException {
        ByteBuffer in = ByteBuffer.wrap(Files.readAllBytes(file));
        List<Record> out = new ArrayList<>();
        try {
            int header = in.getInt();
            boolean tpk1 = header == TPK1;
            int count = tpk1 ? in.getInt() : header;
            if (count < 1 || count > MAX_PACK_REGIONS)
                throw new IllegalArgumentException("it says it holds " + count + " regions");
            for (int i = 0; i < count; i++) {
                Record r = new Record();
                r.objectsId = in.getInt();
                r.terrainId = in.getInt();
                r.x = in.getInt();
                r.y = in.getInt();
                r.flags = tpk1 ? Byte.toUnsignedInt(in.get()) : -1;
                if (tpk1 && r.flags != 0)
                    throw new IllegalArgumentException(
                            "region " + (i + 1) + " has flags the server does not take");
                r.objects = part(in);
                r.terrain = part(in);
                if (MapFormat.regionIdOf(r.objectsId) != MapFormat.regionIdOf(r.terrainId))
                    throw new IllegalArgumentException("region " + (i + 1) + " names two regions");
                out.add(r);
            }
            if (in.hasRemaining())
                throw new IllegalArgumentException(in.remaining() + " bytes after the last region");
        } catch (BufferUnderflowException | IllegalArgumentException e) {
            throw new Refused(
                    "customs/maps/"
                            + file.getFileName()
                            + " is not a map pack the server can read"
                            + (e.getMessage() == null ? "" : ": " + e.getMessage()));
        }
        return out;
    }

    private static byte[] part(ByteBuffer in) {
        int length = in.getInt();
        if (length < 0 || length > MAX_PART || length > in.remaining())
            throw new IllegalArgumentException("a part is cut short");
        byte[] out = new byte[length];
        in.get(out);
        return out;
    }

    /** [file] again, in its own layout and order, with one region's halves replaced. */
    private static byte[] rewritePack(Path file, int regionId, byte[] terrain, byte[] objects)
            throws IOException {
        byte[] raw = Files.readAllBytes(file);
        boolean tpk1 = raw.length >= Integer.BYTES && ByteBuffer.wrap(raw).getInt() == TPK1;
        List<Record> records = parsePack(file);
        for (Record r : records) {
            if (MapFormat.regionIdOf(r.terrainId) == regionId) {
                r.terrain = terrain;
                r.objects = objects;
            }
        }
        return writePack(tpk1, records);
    }

    private static byte[] newPack(int regionId, byte[] terrain, byte[] objects) throws IOException {
        Record r = new Record();
        r.objectsId = r.terrainId = regionId;
        r.flags = 0;
        r.terrain = terrain;
        r.objects = objects;
        return writePack(true, List.of(r));
    }

    private static byte[] writePack(boolean tpk1, List<Record> records) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        if (tpk1) out.writeInt(TPK1);
        out.writeInt(records.size());
        for (Record r : records) {
            out.writeInt(r.objectsId);
            out.writeInt(r.terrainId);
            out.writeInt(r.x);
            out.writeInt(r.y);
            if (tpk1) out.writeByte(0);
            out.writeInt(r.objects.length);
            out.write(r.objects);
            out.writeInt(r.terrain.length);
            out.write(r.terrain);
        }
        out.flush();
        return bytes.toByteArray();
    }

    // --- the two text files ------------------------------------------------------------------

    /**
     * An object placement as the objects stream holds it: id, position in the region (level, x, y),
     * shape and rotation.
     */
    record Loc(int id, int coord, int attributes) {}

    private static final class Addition {
        final int line, id, x, z, level, shape, rotation;

        Addition(int line, int[] v) {
            this.line = line;
            id = v[ID_FIELD];
            x = v[X_FIELD];
            z = v[Z_FIELD];
            level = v[LEVEL_FIELD];
            shape = v[SHAPE_FIELD];
            rotation = v[ROTATION_FIELD];
        }

        int regionId() {
            return MapFormat.regionId(MapFormat.region(x), MapFormat.region(z));
        }

        Loc loc() {
            return new Loc(
                    id,
                    MapFormat.packTile(level, MapFormat.local(x), MapFormat.local(z)),
                    MapFormat.attributes(shape, rotation));
        }
    }

    private static final class Removal {
        final int line, id, x, z, level;
        final Integer shape, rotation;

        Removal(int line, int[] v) {
            this.line = line;
            id = v[ID_FIELD];
            x = v[X_FIELD];
            z = v[Z_FIELD];
            level = v[LEVEL_FIELD];
            shape = v.length == REMOVAL_MAX_NUMBERS ? v[SHAPE_FIELD] : null;
            rotation = v.length == REMOVAL_MAX_NUMBERS ? v[ROTATION_FIELD] : null;
        }

        int regionId() {
            return MapFormat.regionId(MapFormat.region(x), MapFormat.region(z));
        }

        boolean matches(int regionId, Loc l) {
            int wx = MapFormat.regionBase(MapFormat.regionX(regionId)) + MapFormat.tileX(l.coord());
            int wz = MapFormat.regionBase(MapFormat.regionY(regionId)) + MapFormat.tileY(l.coord());
            return l.id() == id
                    && wx == x
                    && wz == z
                    && MapFormat.tilePlane(l.coord()) == level
                    && (shape == null || MapFormat.type(l.attributes()) == shape)
                    && (rotation == null || MapFormat.rotation(l.attributes()) == rotation);
        }
    }

    private static void readRemovals(Path file, List<Removal> into) throws IOException {
        for (int[] v : numbers(file, REMOVAL_MIN_NUMBERS, REMOVAL_MAX_NUMBERS))
            into.add(new Removal(lineOf(v), strip(v)));
    }

    private static void readAdditions(Path file, List<Addition> into) throws IOException {
        for (int[] v : numbers(file, ADDITION_NUMBERS, ADDITION_NUMBERS))
            into.add(new Addition(lineOf(v), strip(v)));
    }

    /**
     * What becomes of the additions the edit no longer has where their lines put them. An object
     * the edit moved or turned takes its line along: the nearest object of its id that is new to
     * the region becomes the line's object, and is left out of the saved objects as the other
     * additions are. One the edit took away loses its line. Both used to be refused, and the line
     * had to be changed by hand before the region would save (reported 2026-12-14, the home
     * teleport portal).
     *
     * @return by line number, the line's new numbers, or null to take the line out
     */
    private static Map<Integer, String> followAdditions(
            List<Addition> gone, List<Loc> toSave, List<Loc> baseObjects, int regionId) {
        Map<Integer, String> edits = new LinkedHashMap<>();
        if (gone.isEmpty()) return edits;
        List<Loc> fresh = new ArrayList<>(toSave);
        for (Loc l : baseObjects) fresh.remove(l);
        for (Addition a : gone) {
            Loc best = null;
            int bestDistance = Integer.MAX_VALUE;
            for (Loc l : fresh) {
                int d = distance(a.loc().coord(), l.coord());
                if (l.id() == a.id && d < bestDistance) {
                    best = l;
                    bestDistance = d;
                }
            }
            if (best == null) {
                edits.put(a.line, null);
                continue;
            }
            fresh.remove(best);
            toSave.remove(best);
            edits.put(a.line, additionLine(regionId, best));
        }
        return edits;
    }

    /** Tiles apart, with any other plane farther than anywhere on this one. */
    private static int distance(int from, int to) {
        return Math.max(
                        Math.abs(MapFormat.tileX(from) - MapFormat.tileX(to)),
                        Math.abs(MapFormat.tileY(from) - MapFormat.tileY(to)))
                + MapFormat.TILES_PER_REGION
                        * Math.abs(MapFormat.tilePlane(from) - MapFormat.tilePlane(to));
    }

    /**
     * An addition line's numbers for [l] in region [regionId]: id, x, z, level, shape, rotation.
     */
    private static String additionLine(int regionId, Loc l) {
        int x = MapFormat.regionBase(MapFormat.regionX(regionId)) + MapFormat.tileX(l.coord());
        int z = MapFormat.regionBase(MapFormat.regionY(regionId)) + MapFormat.tileY(l.coord());
        return l.id()
                + " "
                + x
                + " "
                + z
                + " "
                + MapFormat.tilePlane(l.coord())
                + " "
                + MapFormat.type(l.attributes())
                + " "
                + MapFormat.rotation(l.attributes());
    }

    private static final Pattern ADDITION_NUMBERS_TEXT =
            Pattern.compile("-?\\d+(?:[ \\t]+-?\\d+){" + (ADDITION_NUMBERS - 1) + "}");

    private enum LineKind {
        BLANK,
        COMMENT,
        DATA
    }

    private static LineKind kindOf(String line) {
        int hash = line.indexOf('#');
        if (!(hash >= 0 ? line.substring(0, hash) : line).isBlank()) return LineKind.DATA;
        return hash >= 0 ? LineKind.COMMENT : LineKind.BLANK;
    }

    /**
     * [file] with [edits] made: a line's numbers replaced, keeping what is around them, or the line
     * taken out. A comment standing over lines that are all taken out goes with them, as it no
     * longer describes anything; one over a group that keeps a line stays. Every other byte, line
     * ends included, is kept. Lines are counted as {@link Files#readAllLines} counts them, which is
     * how the line numbers were read.
     */
    static byte[] editLines(byte[] file, Map<Integer, String> edits) {
        String text = new String(file, StandardCharsets.ISO_8859_1);
        List<String> lines = new ArrayList<>(); // each with its line end
        int start = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c != '\n' && c != '\r') continue;
            if (c == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') i++;
            lines.add(text.substring(start, i + 1));
            start = i + 1;
        }
        if (start < text.length()) lines.add(text.substring(start));
        boolean[] drop = new boolean[lines.size()];
        for (Map.Entry<Integer, String> e : edits.entrySet()) {
            int i = e.getKey() - 1;
            if (e.getValue() == null) {
                drop[i] = true;
                continue;
            }
            String line = lines.get(i);
            Matcher m = ADDITION_NUMBERS_TEXT.matcher(line);
            if (!m.find())
                throw new Refused(ADDITIONS + " line " + e.getKey() + " is not an addition line");
            lines.set(i, line.substring(0, m.start()) + e.getValue() + line.substring(m.end()));
        }
        for (int i = 0; i < lines.size(); ) {
            int comments = i;
            while (i < lines.size() && kindOf(lines.get(i)) == LineKind.COMMENT) i++;
            int data = i;
            while (i < lines.size() && kindOf(lines.get(i)) == LineKind.DATA) i++;
            boolean allGone = data < i;
            for (int k = data; k < i; k++) allGone &= drop[k];
            if (allGone) for (int k = comments; k < data; k++) drop[k] = true;
            if (comments == i) i++;
        }
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < lines.size(); i++) if (!drop[i]) out.append(lines.get(i));
        return out.toString().getBytes(StandardCharsets.ISO_8859_1);
    }

    /** Each non-comment line's numbers, with the line number appended as the last element. */
    private static List<int[]> numbers(Path file, int min, int max) throws IOException {
        List<int[]> out = new ArrayList<>();
        if (!Files.isRegularFile(file)) return out;
        List<String> lines = Files.readAllLines(file);
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            int hash = line.indexOf('#');
            line = (hash >= 0 ? line.substring(0, hash) : line).trim();
            if (line.isEmpty()) continue;
            String[] parts = line.split("\\s+");
            if (parts.length != min && parts.length != max) {
                throw new Refused(
                        "customs/maps/"
                                + file.getFileName()
                                + " line "
                                + (i + 1)
                                + " is not a line the server reads");
            }
            int[] v = new int[parts.length + 1];
            try {
                for (int k = 0; k < parts.length; k++) v[k] = Integer.parseInt(parts[k]);
            } catch (NumberFormatException e) {
                throw new Refused(
                        "customs/maps/"
                                + file.getFileName()
                                + " line "
                                + (i + 1)
                                + " is not all numbers");
            }
            v[parts.length] = i + 1;
            out.add(v);
        }
        return out;
    }

    private static int lineOf(int[] v) {
        return v[v.length - 1];
    }

    private static int[] strip(int[] v) {
        return Arrays.copyOf(v, v.length - 1);
    }

    // --- the two streams ----------------------------------------------------------------------

    /** The tiles of a terrain file, without revision 241's trailing byte. */
    private static byte[] tilesOf(byte[] terrain) {
        int tiles = tilesLength(terrain);
        return tiles < 0 ? terrain : Arrays.copyOf(terrain, tiles);
    }

    /**
     * Whether UCM's codec gives [terrain]'s tiles back exactly, with nothing after them but the one
     * 0 byte.
     */
    private static boolean roundTrips(byte[] terrain) {
        if (terrainLength(terrain) != terrain.length) return false;
        byte[] again = DatMaps.encodeTerrain(DatMaps.decode(terrain, null), false);
        return Arrays.equals(again, tilesOf(terrain));
    }

    /**
     * As the server measures terrain: 4 levels of 64 x 64 tiles, then optionally one 0 byte. -1
     * when not terrain.
     */
    static int terrainLength(byte[] data) {
        int tiles = tilesLength(data);
        if (tiles < 0) return -1;
        if (tiles == data.length) return tiles;
        return tiles + 1 == data.length && data[tiles] == 0 ? data.length : -1;
    }

    private static int tilesLength(byte[] data) {
        return MapFormat.terrainLength(data, false);
    }

    static int objectsLength(byte[] data) {
        try {
            int[] at = {0};
            decodeObjects(data, at);
            return at[0];
        } catch (RuntimeException e) {
            return -1;
        }
    }

    static List<Loc> decodeObjects(byte[] data) {
        return decodeObjects(data, new int[1]);
    }

    private static List<Loc> decodeObjects(byte[] b, int[] p) {
        if (b.length == 0) throw new IllegalArgumentException("empty");
        List<Loc> out = new ArrayList<>();
        int id = -1;
        boolean ended = false;
        while (p[0] < b.length) {
            int delta = 0, v;
            while ((v = MapFormat.smart(b, p)) == MapFormat.SMART_MAX) delta += MapFormat.SMART_MAX;
            delta += v;
            if (delta == 0) {
                ended = true;
                break;
            }
            id += delta;
            int coord = 0;
            boolean groupEnded = false;
            while (p[0] < b.length) {
                int step = MapFormat.smart(b, p);
                if (step == 0) {
                    groupEnded = true;
                    break;
                }
                coord += step - 1;
                if (coord < 0 || coord > MAX_COORD)
                    throw new IllegalArgumentException("coordinate");
                int attributes = Byte.toUnsignedInt(b[p[0]++]);
                if (MapFormat.type(attributes) > MAX_SHAPE)
                    throw new IllegalArgumentException("shape");
                out.add(new Loc(id, coord, attributes));
            }
            if (!groupEnded) throw new IllegalArgumentException("group not ended");
        }
        if (!ended) throw new IllegalArgumentException("stream not ended");
        return out;
    }

    /** The server's own encoding: by id, then position, then shape and rotation. */
    static byte[] encodeObjects(List<Loc> locs) {
        List<Loc> sorted = new ArrayList<>(locs);
        sorted.sort(
                Comparator.comparingInt(Loc::id)
                        .thenComparingInt(Loc::coord)
                        .thenComparingInt(Loc::attributes));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int lastId = -1, i = 0;
        while (i < sorted.size()) {
            int id = sorted.get(i).id();
            MapFormat.writeChainedSmart(out, id - lastId);
            lastId = id;
            int lastCoord = 0;
            for (; i < sorted.size() && sorted.get(i).id() == id; i++) {
                Loc l = sorted.get(i);
                MapFormat.writeSmart(out, l.coord() - lastCoord + 1);
                out.write(l.attributes());
                lastCoord = l.coord();
            }
            out.write(MapFormat.LOCATIONS_END);
        }
        out.write(MapFormat.LOCATIONS_END);
        return out.toByteArray();
    }

    /** The same placements, as many of each, in any order. */
    static boolean sameLocs(List<Loc> a, List<Loc> b) {
        if (a.size() != b.size()) return false;
        Map<Loc, Integer> count = new HashMap<>();
        for (Loc l : a) count.merge(l, 1, Integer::sum);
        for (Loc l : b) {
            Integer n = count.get(l);
            if (n == null || n == 0) return false;
            count.put(l, n - 1);
        }
        return true;
    }
}
