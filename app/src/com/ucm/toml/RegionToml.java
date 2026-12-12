package com.ucm.toml;

import com.ucm.cache.MapFormat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A map region as editable text: {@code data/cache/toml/1_patches/region/X_Y/region.toml}.
 *
 * <p>Sections are {@code [localX_localY_plane]} and carry the raw cache opcodes rather than decoded
 * values, because that is what round-trips. {@code attr} is the tile settings opcode, so the
 * blocked flag is {@code ((attr - 49) & 1) != 0} - see {@link #blocked}. That indirection is the
 * whole reason this class exists: an invisible wall is a tile whose {@code attr} has bit 0 set and
 * which draws nothing, and until now finding one meant reverse engineering a binary.
 *
 * <p>{@link #serialize()} reproduces {@code region_toml.py}'s output byte for byte - same section
 * order, same key order, same spacing. {@code RegionTomlTests} asserts that against a real dumped
 * region, because a serializer that reformats turns every map edit into an unreviewable diff.
 */
public final class RegionToml {

    public static final int SIZE = MapFormat.REGION_TILES;
    public static final int PLANES = MapFormat.PLANES;

    /** The opcode range for tile settings; the stored value is 49 + settings. */
    private static final int SETTINGS_BASE = MapFormat.SETTINGS_BASE;

    /** The keys before the numbers in an object's inline table. */
    private static final String ID_KEY = "id =", ATTRIBUTES_KEY = "attributes =";

    /** A section name is x, y and plane. */
    private static final int SECTION_PARTS = 3;

    /** One object on a tile. {@code attributes} packs type and rotation. */
    public static final class Loc {
        public int id;
        public int attributes;

        public Loc(int id, int attributes) {
            this.id = id;
            this.attributes = attributes;
        }

        public int type() {
            return MapFormat.type(attributes);
        }

        public int rotation() {
            return MapFormat.rotation(attributes);
        }
    }

    /**
     * One tile. Null means the opcode is absent, which is not the same as zero - settings 0 has no
     * opcode at all, so clearing the last flag has to remove {@code attr} rather than write 49.
     */
    public static final class Tile {
        public Integer height;
        public Integer attr;
        public Integer attrUnderlay;
        public Integer attrOverlay;
        public Integer overlay;
        public final List<Loc> objects = new ArrayList<>();

        boolean empty() {
            return height == null
                    && attr == null
                    && attrUnderlay == null
                    && attrOverlay == null
                    && overlay == null
                    && objects.isEmpty();
        }
    }

    private final Map<Integer, Tile> tiles = new LinkedHashMap<>();

    private static int key(int x, int y, int z) {
        return MapFormat.packTile(z, x, y);
    }

    /** The tile at these coordinates, created empty if it has no section yet. */
    public Tile tile(int x, int y, int z) {
        return tiles.computeIfAbsent(key(x, y, z), k -> new Tile());
    }

    /** The tile at these coordinates, or null if the file has no section for it. */
    public Tile peek(int x, int y, int z) {
        return tiles.get(key(x, y, z));
    }

    /**
     * Copies a tile's paint onto another, leaving the ground where it is.
     *
     * <p>Height is not paint. Copying a patch of floor is asking for its underlay, overlay and
     * shape - the look of it - and pasting that onto a slope used to flatten the slope to wherever
     * the copy came from, so a texture borrowed from level ground carved a step into a hillside.
     * The destination keeps its own height and only the surface changes.
     *
     * <p>The exception is a tile the file has never described. There is nothing to keep in that
     * case, and leaving it unset writes a tile with no height at all - which is not "unchanged", it
     * is zero, and a hole in the map. Those take the copied height, because some height is the only
     * safe answer.
     */
    public static void pasteFloor(Tile into, Tile from) {
        if (into == null || from == null) {
            return;
        }
        if (into.height == null) {
            into.height = from.height;
        }
        into.attr = from.attr;
        into.attrUnderlay = from.attrUnderlay;
        into.attrOverlay = from.attrOverlay;
        into.overlay = from.overlay;
    }

    // --- the flag this editor exists for --------------------------------

    /**
     * Whether this column is a bridge.
     *
     * <p>Bit 2 of the settings on <b>plane 1</b>, wherever it appears, means the things stored one
     * plane up are what you actually walk on here - a bridge deck over water, or a raised floor
     * with the space beneath it. The client draws them a level lower than they are stored, which is
     * why a region can look like it has furniture filed on the wrong plane when it does not.
     *
     * <p>Read from plane 1 whatever plane is being asked about, because that is the one place the
     * flag is kept.
     */
    public boolean bridge(int x, int y) {
        Tile tile = peek(x, y, MapFormat.BRIDGE_PLANE);
        return tile != null
                && tile.attr != null
                && ((tile.attr - SETTINGS_BASE) & MapFormat.SETTING_BRIDGE) != 0;
    }

    public boolean blocked(int x, int y, int z) {
        Tile tile = peek(x, y, z);
        return tile != null
                && tile.attr != null
                && ((tile.attr - SETTINGS_BASE) & MapFormat.SETTING_BLOCKED) != 0;
    }

    /**
     * The whole settings byte for one tile, or zero where it has none.
     *
     * <p>{@link #bridge} and {@link #blocked} name the two bits this editor edits. The map view
     * needs the others: which plane's ground the client paints on a tile is decided by bits 2, 8
     * and 16 together, so it reads them as a set rather than one predicate at a time.
     */
    public int settings(int x, int y, int z) {
        Tile tile = peek(x, y, z);
        return tile == null || tile.attr == null ? 0 : tile.attr - SETTINGS_BASE;
    }

    /**
     * Sets or clears the blocked flag, leaving the tile's other settings bits alone. Clearing the
     * last bit drops the opcode entirely, which is what the cache expects - writing 49 would be
     * read back as an overlay and desync the whole file.
     */
    public void setBlocked(int x, int y, int z, boolean value) {
        setSetting(x, y, z, MapFormat.SETTING_BLOCKED, value);
    }

    /**
     * Sets or clears the bridge flag on a column.
     *
     * <p>No plane argument, deliberately: the flag only means anything on plane 1, which is where
     * {@link #bridge} reads it from whatever plane it is asked about. Taking a plane here would let
     * a caller write it somewhere it would never be read back.
     */
    public void setBridge(int x, int y, boolean value) {
        setSetting(x, y, MapFormat.BRIDGE_PLANE, MapFormat.SETTING_BRIDGE, value);
    }

    /**
     * One bit of a tile's settings, leaving the others alone.
     *
     * <p>Clearing the last bit drops the opcode entirely, which is what the cache expects - writing
     * 49 would be read back as an overlay and desync the whole file.
     */
    private void setSetting(int x, int y, int z, int bit, boolean value) {
        Tile tile = tile(x, y, z);
        int settings = tile.attr == null ? 0 : tile.attr - SETTINGS_BASE;
        settings = value ? (settings | bit) : (settings & ~bit);
        tile.attr = settings == 0 ? null : SETTINGS_BASE + settings;
    }

    // --- parsing --------------------------------------------------------

    public static RegionToml parse(String text) {
        RegionToml region = new RegionToml();
        Tile current = null;
        int x = 0, y = 0, z = 0;

        for (String rawLine : text.split("\n", -1)) {
            String line = rawLine.trim();
            if (line.isEmpty()) {
                continue;
            }
            if (line.charAt(0) == '[' && line.endsWith("]") && line.indexOf('_') > 0) {
                String[] parts = line.substring(1, line.length() - 1).split("_");
                if (parts.length != SECTION_PARTS) {
                    continue;
                }
                x = Integer.parseInt(parts[0]);
                y = Integer.parseInt(parts[1]);
                z = Integer.parseInt(parts[2]);
                current = region.tile(x, y, z);
                continue;
            }
            if (current == null) {
                continue;
            }
            int eq = line.indexOf('=');
            if (eq < 0) {
                continue;
            }
            String name = line.substring(0, eq).trim();
            String value = line.substring(eq + 1).trim();
            switch (name) {
                case "height" -> current.height = Integer.parseInt(value);
                case "attr" -> current.attr = parseBracketed(value);
                case "attr_underlay" -> current.attrUnderlay = parseBracketed(value);
                case "attr_overlay" -> current.attrOverlay = Integer.parseInt(value);
                case "overlay" -> current.overlay = Integer.parseInt(value);
                case "objects" -> parseObjects(value, current.objects);
                default -> {}
            }
        }
        return region;
    }

    private static Integer parseBracketed(String value) {
        String inner = value.replace("[", "").replace("]", "").trim();
        return inner.isEmpty() ? null : Integer.valueOf(inner);
    }

    private static void parseObjects(String value, List<Loc> into) {
        int at = 0;
        while (true) {
            int idAt = value.indexOf(ID_KEY, at);
            if (idAt < 0) {
                return;
            }
            int attrAt = value.indexOf(ATTRIBUTES_KEY, idAt);
            if (attrAt < 0) {
                return;
            }
            into.add(
                    new Loc(
                            readInt(value, idAt + ID_KEY.length()),
                            readInt(value, attrAt + ATTRIBUTES_KEY.length())));
            at = attrAt + ATTRIBUTES_KEY.length();
        }
    }

    private static int readInt(String text, int from) {
        int i = from;
        while (i < text.length() && text.charAt(i) == ' ') {
            i++;
        }
        int start = i;
        while (i < text.length() && (Character.isDigit(text.charAt(i)) || text.charAt(i) == '-')) {
            i++;
        }
        return Integer.parseInt(text.substring(start, i));
    }

    // --- serializing ----------------------------------------------------

    /**
     * Rebuilds the file. Iteration is plane, then x, then y - matching the order the cache stores
     * tiles in, so a diff of two dumps only shows real changes. Tiles with nothing on them are
     * omitted, exactly as the dumper does.
     */
    public String serialize() {
        StringBuilder out = new StringBuilder();
        for (int z = 0; z < PLANES; z++) {
            for (int x = 0; x < SIZE; x++) {
                for (int y = 0; y < SIZE; y++) {
                    Tile tile = peek(x, y, z);
                    if (tile == null || tile.empty()) {
                        continue;
                    }
                    out.append('[')
                            .append(x)
                            .append('_')
                            .append(y)
                            .append('_')
                            .append(z)
                            .append("]\n");
                    if (tile.height != null) {
                        out.append("height = ").append(tile.height).append('\n');
                    }
                    if (tile.attr != null) {
                        out.append("attr = [").append(tile.attr).append("]\n");
                    }
                    if (tile.attrUnderlay != null) {
                        out.append("attr_underlay = [").append(tile.attrUnderlay).append("]\n");
                    }
                    if (tile.attrOverlay != null) {
                        out.append("attr_overlay = ").append(tile.attrOverlay).append('\n');
                        out.append("overlay = ").append(tile.overlay).append('\n');
                    }
                    if (!tile.objects.isEmpty()) {
                        out.append("objects = [");
                        for (int i = 0; i < tile.objects.size(); i++) {
                            Loc loc = tile.objects.get(i);
                            if (i > 0) {
                                out.append(", ");
                            }
                            out.append("{ id = ")
                                    .append(loc.id)
                                    .append(", attributes = ")
                                    .append(loc.attributes)
                                    .append(" }");
                        }
                        out.append("]\n");
                    }
                    out.append('\n');
                }
            }
        }
        // The dumper joins with newlines rather than appending one after the last
        // blank line, so trim exactly one trailing newline to match it.
        if (out.length() > 0 && out.charAt(out.length() - 1) == '\n') {
            out.setLength(out.length() - 1);
        }
        return out.toString();
    }

    /** Every tile with the blocked flag set, as {x, y, z} triples. */
    public List<int[]> blockedTiles() {
        List<int[]> found = new ArrayList<>();
        for (int z = 0; z < PLANES; z++) {
            for (int x = 0; x < SIZE; x++) {
                for (int y = 0; y < SIZE; y++) {
                    if (blocked(x, y, z)) {
                        found.add(new int[] {x, y, z});
                    }
                }
            }
        }
        return found;
    }
}
