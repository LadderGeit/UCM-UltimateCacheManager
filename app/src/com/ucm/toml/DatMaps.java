package com.ucm.toml;

import com.ucm.cache.CacheBytes;
import com.ucm.cache.MapFormat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Raw map files, as other servers hand them around, turned into region.toml.
 *
 * <p>A region is two files: terrain (heights, floors, tile flags) and landscape (the objects
 * standing on it). Exported from someone else's cache they arrive as loose {@code .dat} files named
 * after an id and whatever the exporter typed, eg {@code 8755 priff dono.dat}, and the two halves
 * have to be matched up again before either means anything.
 *
 * <p>The format is recognised from the bytes, never from the name. A file is only accepted as
 * terrain if decoding it lands on exactly 4 planes of 64 by 64 tiles and exactly the last byte, and
 * as landscape only if the object stream ends exactly at the end of the file - so a file that
 * merely looks plausible is reported, not half-imported.
 *
 * <p>Two terrain encodings are understood:
 *
 * <ul>
 *   <li><b>Current</b> (OSRS rev ~209 onwards, which is what this project's own cache uses): each
 *       opcode is two bytes and an overlay id is two bytes.
 *   <li><b>Legacy</b> (older revisions): one-byte opcodes, one-byte overlay.
 * </ul>
 *
 * Both carry the same opcode numbers, and region.toml stores those raw, so both end up as the same
 * toml. Revision 241 ends current-format terrain with one more 0 byte after the tiles; that is
 * accepted too.
 *
 * <p>Map packs ({@code .pack}, several regions in one file) are read here as well, through {@link
 * PackMaps}, and the encoders below are what writes them back.
 *
 * <p>Checked against the project's own dump: four stock regions pulled raw out of the packed cache
 * decode to their {@code 0_jagex} region.toml with no differing tile.
 *
 * <p>Also a command-line tool:
 *
 * <pre>
 *   java -cp ucm.jar com.ucm.toml.DatMaps &lt;out folder&gt; &lt;.zip | folder | .dat&gt;...
 * </pre>
 */
public final class DatMaps {

    /**
     * The offset one exporter adds to a terrain id to name its landscape file: {@code 8755} for the
     * terrain, {@code 16785971} for its objects. With it, the terrain id is the region id itself.
     */
    public static final long LANDSCAPE_OFFSET = 1L << 24;

    /** What a file turned out to be. */
    public enum Kind {
        TERRAIN,
        TERRAIN_LEGACY,
        LANDSCAPE,
        UNKNOWN;

        public boolean terrain() {
            return this == TERRAIN || this == TERRAIN_LEGACY;
        }
    }

    /** One file as supplied, before pairing. */
    public static final class Input {
        /** The file name as given, for messages. */
        public final String fileName;

        /** The leading number of the name, or null when there is none. */
        public final Long id;

        /** The rest of the name, cleaned up - "priff dono". */
        public final String label;

        public final byte[] data;
        public final Kind kind;

        Input(String fileName, byte[] data) {
            this.fileName = fileName;
            this.data = data;
            Matcher m = NAME.matcher(stripExtension(fileName));
            if (m.matches()) {
                this.id = Long.parseLong(m.group(1));
                this.label = cleanLabel(m.group(2));
            } else {
                this.id = null;
                this.label = cleanLabel(stripExtension(fileName));
            }
            this.kind = sniff(data);
        }
    }

    /** One map ready to import: terrain, objects, or both. */
    public static final class Found {
        public final String name;
        public final Input terrain;
        public final Input landscape;

        /** Region the files name themselves as, or -1 when they do not say. */
        public final int regionX;

        public final int regionY;

        Found(String name, Input terrain, Input landscape, int regionX, int regionY) {
            this.name = name;
            this.terrain = terrain;
            this.landscape = landscape;
            this.regionX = regionX;
            this.regionY = regionY;
        }

        public boolean hasRegion() {
            return regionX >= 0 && regionY >= 0;
        }

        /** The source files, for the library's record of where a map came from. */
        public String sources() {
            StringBuilder out = new StringBuilder();
            if (terrain != null) {
                out.append(terrain.fileName);
            }
            if (landscape != null) {
                if (out.length() > 0) {
                    out.append(" + ");
                }
                out.append(landscape.fileName);
            }
            return out.toString();
        }

        /** Decodes both halves into one region. */
        public RegionToml toRegion() {
            RegionToml region = new RegionToml();
            if (terrain != null) {
                decodeTerrain(terrain.data, terrain.kind == Kind.TERRAIN_LEGACY, region);
            }
            if (landscape != null) {
                decodeLandscape(landscape.data, region);
            }
            return region;
        }
    }

    /** The outcome of reading a batch of files. */
    public static final class Result {
        public final List<Found> maps = new ArrayList<>();

        /** Files that decoded as neither, with the reason. */
        public final List<String> skipped = new ArrayList<>();
    }

    /** "8755 priff dono" - a number, then whatever the exporter wrote. */
    private static final Pattern NAME = Pattern.compile("^\\s*(\\d+)\\s*(.*)$");

    private DatMaps() {}

    // --- reading ------------------------------------------------------------

    /**
     * Reads every map file under the given paths: loose .dat files, folders of them, and zips of
     * them. Anything else is ignored.
     */
    public static Result read(List<Path> paths) throws IOException {
        List<Input> inputs = new ArrayList<>();
        List<Found> packed = new ArrayList<>();
        List<String> packSkipped = new ArrayList<>();
        for (Path p : paths) {
            collect(p, inputs, packed, packSkipped);
        }
        Result result = pair(inputs);
        // A pack names every region it holds, so its maps need no pairing.
        result.maps.addAll(packed);
        result.skipped.addAll(packSkipped);
        return result;
    }

    private static void collect(Path p, List<Input> into, List<Found> packed, List<String> skipped)
            throws IOException {
        if (Files.isDirectory(p)) {
            try (var stream = Files.list(p)) {
                for (Path child : stream.sorted().toList()) {
                    collect(child, into, packed, skipped);
                }
            }
            return;
        }
        if (PackMaps.isPack(p)) {
            PackMaps.read(p, packed, skipped);
            return;
        }
        String name = p.getFileName().toString();
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".zip")) {
            try (InputStream in = Files.newInputStream(p);
                    ZipInputStream zip = new ZipInputStream(in)) {
                ZipEntry e;
                while ((e = zip.getNextEntry()) != null) {
                    String entry = e.getName();
                    String leaf = entry.substring(entry.lastIndexOf('/') + 1);
                    if (!e.isDirectory() && leaf.toLowerCase(Locale.ROOT).endsWith(".dat")) {
                        into.add(new Input(leaf, zip.readAllBytes()));
                    }
                }
            }
        } else if (lower.endsWith(".dat")) {
            into.add(new Input(name, Files.readAllBytes(p)));
        }
    }

    /**
     * Matches terrain with its landscape.
     *
     * <p>Two naming schemes turn up, sometimes in the same batch. One names the landscape {@code
     * terrain id + 2^24}, and then the terrain id is the region id - which is the only time a file
     * says where it belongs. The other simply numbers the pair consecutively, terrain then
     * landscape, and says nothing about the region. The second is only trusted when the two names
     * agree, so two unrelated maps that happen to sit next to each other are not glued together.
     */
    static Result pair(List<Input> inputs) {
        Result result = new Result();
        Map<Long, Input> byId = new HashMap<>();
        for (Input in : inputs) {
            if (in.id != null) {
                byId.put(in.id, in);
            }
        }
        Set<Input> used = new HashSet<>();
        List<Input> terrains = new ArrayList<>();
        for (Input in : inputs) {
            if (in.kind.terrain()) {
                terrains.add(in);
            } else if (in.kind == Kind.UNKNOWN) {
                result.skipped.add(in.fileName + " - not a map file this can read");
            }
        }
        terrains.sort(
                Comparator.comparing((Input in) -> in.id == null ? Long.MAX_VALUE : in.id)
                        .thenComparing(in -> in.fileName));

        for (Input t : terrains) {
            Input land = null;
            int rx = -1;
            int ry = -1;
            if (t.id != null) {
                Input offset = byId.get(t.id + LANDSCAPE_OFFSET);
                if (offset != null && offset.kind == Kind.LANDSCAPE && !used.contains(offset)) {
                    land = offset;
                    if (t.id < MapFormat.REGION_ID_LIMIT) {
                        rx = MapFormat.regionX(t.id.intValue());
                        ry = MapFormat.regionY(t.id.intValue());
                    }
                } else {
                    Input next = byId.get(t.id + 1);
                    if (next != null
                            && next.kind == Kind.LANDSCAPE
                            && !used.contains(next)
                            && next.label.equalsIgnoreCase(t.label)) {
                        land = next;
                    }
                }
            }
            used.add(t);
            if (land != null) {
                used.add(land);
            }
            result.maps.add(new Found(mapName(t, rx, ry), t, land, rx, ry));
        }

        // Objects with no terrain to stand on still import: someone may want
        // them over an existing floor. Named so the library says what they are.
        for (Input in : inputs) {
            if (in.kind == Kind.LANDSCAPE && !used.contains(in)) {
                result.maps.add(
                        new Found(mapName(in, -1, -1) + " (objects only)", null, in, -1, -1));
            }
        }
        return result;
    }

    private static String mapName(Input in, int rx, int ry) {
        String base = in.label.isEmpty() ? "map" : in.label;
        if (rx >= 0) {
            return base + " " + rx + "_" + ry;
        }
        return in.id == null ? base : base + " #" + in.id;
    }

    // --- recognising --------------------------------------------------------

    /** Which format the bytes are, by decoding rather than guessing. */
    public static Kind sniff(byte[] data) {
        int current = terrainLength(data, false);
        // Revision 241 adds one 0 byte after the tiles: the server's own exports have it.
        if (current == data.length
                || (current >= 0 && current == data.length - 1 && data[current] == 0)) {
            return Kind.TERRAIN;
        }
        if (terrainLength(data, true) == data.length) {
            return Kind.TERRAIN_LEGACY;
        }
        if (landscapeLength(data) == data.length) {
            return Kind.LANDSCAPE;
        }
        return Kind.UNKNOWN;
    }

    /** Bytes consumed by a full 4-plane terrain decode, or -1 if it runs out. */
    private static int terrainLength(byte[] b, boolean legacy) {
        return MapFormat.terrainLength(b, legacy);
    }

    /** Bytes consumed by the object stream, or -1 if it runs out. */
    private static int landscapeLength(byte[] b) {
        int[] p = {0};
        try {
            while (MapFormat.chainedSmart(b, p) != MapFormat.LOCATIONS_END) {
                while (MapFormat.smart(b, p) != MapFormat.LOCATIONS_END) {
                    p[0] += Byte.BYTES;
                }
            }
            return p[0];
        } catch (ArrayIndexOutOfBoundsException e) {
            return -1;
        }
    }

    // --- decoding -----------------------------------------------------------

    /**
     * Terrain into region tiles. The opcodes go in raw, which is how region.toml stores them:
     * {@code attr} is the settings opcode, {@code attr_underlay} the underlay opcode, {@code
     * attr_overlay} the overlay opcode with its shape and rotation folded in.
     */
    static void decodeTerrain(byte[] b, boolean legacy, RegionToml region) {
        int p = 0;
        for (int z = 0; z < RegionToml.PLANES; z++) {
            for (int x = 0; x < RegionToml.SIZE; x++) {
                for (int y = 0; y < RegionToml.SIZE; y++) {
                    RegionToml.Tile tile = null;
                    while (true) {
                        int op;
                        if (legacy) {
                            op = Byte.toUnsignedInt(b[p++]);
                        } else {
                            op = CacheBytes.u16(b, p);
                            p += CacheBytes.SHORT_BYTES;
                        }
                        if (op == MapFormat.TERRAIN_END) {
                            break;
                        }
                        if (tile == null) {
                            tile = region.tile(x, y, z);
                        }
                        if (op == MapFormat.TERRAIN_HEIGHT) {
                            tile.height = Byte.toUnsignedInt(b[p++]);
                            break;
                        }
                        if (MapFormat.isOverlay(op)) {
                            tile.attrOverlay = op;
                            if (legacy) {
                                tile.overlay = Byte.toUnsignedInt(b[p++]);
                            } else {
                                tile.overlay = (int) (short) CacheBytes.u16(b, p);
                                p += CacheBytes.SHORT_BYTES;
                            }
                        } else if (MapFormat.isSettings(op)) {
                            tile.attr = op;
                        } else {
                            tile.attrUnderlay = op;
                        }
                    }
                }
            }
        }
    }

    /** Objects onto the tiles they stand on. */
    static void decodeLandscape(byte[] b, RegionToml region) {
        int[] p = {0};
        int id = -1;
        int delta;
        while ((delta = MapFormat.chainedSmart(b, p)) != MapFormat.LOCATIONS_END) {
            id += delta;
            int pos = 0;
            int step;
            while ((step = MapFormat.smart(b, p)) != MapFormat.LOCATIONS_END) {
                pos += step - 1;
                int attributes = Byte.toUnsignedInt(b[p[0]++]);
                region.tile(MapFormat.tileX(pos), MapFormat.tileY(pos), MapFormat.tilePlane(pos))
                        .objects
                        .add(new RegionToml.Loc(id, attributes));
            }
        }
    }

    /**
     * One map square from its two streams, as a cache holds them: current-format terrain (revision
     * 241's trailing 0 byte is simply not read) and objects, either of which may be null.
     */
    public static RegionToml decode(byte[] terrain, byte[] objects) {
        RegionToml region = new RegionToml();
        if (terrain != null) {
            decodeTerrain(terrain, false, region);
        }
        if (objects != null) {
            decodeLandscape(objects, region);
        }
        return region;
    }

    // --- encoding -----------------------------------------------------------

    /**
     * A region's terrain as a map file holds it, the opposite of {@link #decodeTerrain}: per tile
     * the overlay, settings and underlay opcodes, then the height (which ends the tile) or 0.
     * [legacy] picks the one-byte format. No trailing byte: {@link PackMaps} adds revision 241's.
     */
    public static byte[] encodeTerrain(RegionToml r, boolean legacy) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int z = 0; z < RegionToml.PLANES; z++) {
            for (int x = 0; x < RegionToml.SIZE; x++) {
                for (int y = 0; y < RegionToml.SIZE; y++) {
                    RegionToml.Tile t = r.peek(x, y, z);
                    if (t != null && t.attrOverlay != null) {
                        op(out, t.attrOverlay, legacy);
                        if (legacy) {
                            out.write(t.overlay);
                        } else {
                            out.writeBytes(CacheBytes.u16Bytes(t.overlay));
                        }
                    }
                    if (t != null && t.attr != null) {
                        op(out, t.attr, legacy);
                    }
                    if (t != null && t.attrUnderlay != null) {
                        op(out, t.attrUnderlay, legacy);
                    }
                    if (t != null && t.height != null) {
                        op(out, MapFormat.TERRAIN_HEIGHT, legacy);
                        out.write(t.height);
                    } else {
                        op(out, MapFormat.TERRAIN_END, legacy);
                    }
                }
            }
        }
        return out.toByteArray();
    }

    private static void op(ByteArrayOutputStream out, int op, boolean legacy) {
        if (legacy) {
            out.write(op);
        } else {
            out.writeBytes(CacheBytes.u16Bytes(op));
        }
    }

    /**
     * A region's objects as a map file holds them, the opposite of {@link #decodeLandscape}:
     * grouped by id, positions ascending, both as smart deltas.
     */
    public static byte[] encodeObjects(RegionToml r) {
        Map<Integer, TreeMap<Integer, List<Integer>>> byId = new TreeMap<>();
        for (int z = 0; z < RegionToml.PLANES; z++) {
            for (int x = 0; x < RegionToml.SIZE; x++) {
                for (int y = 0; y < RegionToml.SIZE; y++) {
                    RegionToml.Tile t = r.peek(x, y, z);
                    if (t == null) {
                        continue;
                    }
                    for (RegionToml.Loc loc : t.objects) {
                        byId.computeIfAbsent(loc.id, k -> new TreeMap<>())
                                .computeIfAbsent(
                                        MapFormat.packTile(z, x, y), k -> new ArrayList<>())
                                .add(loc.attributes);
                    }
                }
            }
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int lastId = -1;
        for (var id : byId.entrySet()) {
            // A gap over the largest smart goes as a run of the largest and the rest, as the
            // cache writes it for the high object ids.
            MapFormat.writeChainedSmart(out, id.getKey() - lastId);
            lastId = id.getKey();
            int lastPos = 0;
            for (var pos : id.getValue().entrySet()) {
                for (int attributes : pos.getValue()) {
                    MapFormat.writeSmart(out, pos.getKey() - lastPos + 1);
                    lastPos = pos.getKey();
                    out.write(attributes);
                }
            }
            MapFormat.writeSmart(out, MapFormat.LOCATIONS_END);
        }
        MapFormat.writeSmart(out, MapFormat.LOCATIONS_END);
        return out.toByteArray();
    }

    // --- names --------------------------------------------------------------

    private static String stripExtension(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    /**
     * The exporter's description, tidied. Leading stray numbers go too: one batch names the same
     * map "0 skilling island" and "1 0 skilling island", and those have to read as one name to be
     * paired.
     */
    static String cleanLabel(String raw) {
        String s = raw.trim().replaceAll("\\s+", " ");
        while (s.matches("^\\d+( .*)?$")) {
            int space = s.indexOf(' ');
            s = space < 0 ? "" : s.substring(space + 1);
        }
        return s.trim();
    }

    // --- command line -------------------------------------------------------

    /** {@code DatMaps <out folder> <inputs...>}: writes one folder per map. */
    public static void main(String[] args) throws IOException {
        if (args.length < 2) {
            System.err.println("usage: DatMaps <out folder> <.zip | folder | .dat> ...");
            System.exit(2);
        }
        Path out = Path.of(args[0]);
        List<Path> in = new ArrayList<>();
        for (int i = 1; i < args.length; i++) {
            in.add(Path.of(args[i]));
        }
        Result result = read(in);
        for (Found f : result.maps) {
            Path dir = MapLibrary.freeFolder(out, f.name);
            Files.createDirectories(dir);
            Files.writeString(dir.resolve("region.toml"), f.toRegion().serialize());
            System.out.println(
                    "  "
                            + dir.getFileName()
                            + "   <- "
                            + f.sources()
                            + (f.hasRegion()
                                    ? "   (region " + f.regionX + "_" + f.regionY + ")"
                                    : ""));
        }
        for (String s : result.skipped) {
            System.out.println("  skipped: " + s);
        }
        System.out.println(result.maps.size() + " maps written to " + out.toAbsolutePath());
    }
}
