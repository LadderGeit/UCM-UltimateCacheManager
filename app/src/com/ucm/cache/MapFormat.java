package com.ucm.cache;

import java.io.ByteArrayOutputStream;

/**
 * How the game cache lays out the map: regions of {@link #REGION_TILES} tiles a side on {@link
 * #PLANES} planes, and the location (object) stream's packed numbers. The packed cache check, the
 * map file reader and writer, and the server's custom maps all read and write these, and used to
 * carry their own copies.
 */
public final class MapFormat {
    /** Tiles along each side of a region. */
    public static final int REGION_TILES = 64;

    /** Planes (floors) a region has. */
    public static final int PLANES = 4;

    /** Bits of a region-local coordinate, and of a region coordinate in a region id. */
    private static final int TILE_BITS = Integer.numberOfTrailingZeros(REGION_TILES);

    private static final int REGION_ID_BITS = Byte.SIZE;

    private static final int TILE_MASK = REGION_TILES - 1;
    private static final int PLANE_MASK = PLANES - 1;
    private static final int REGION_MASK = (1 << REGION_ID_BITS) - 1;

    /** Regions (map squares) along each axis of the world. */
    public static final int REGIONS_PER_AXIS = 1 << REGION_ID_BITS;

    /** Region ids are below this; a file named by a larger number holds it in its low bits. */
    public static final int REGION_ID_LIMIT = 1 << 2 * REGION_ID_BITS;

    /** Ends an object id's run of positions, and the whole location stream. */
    public static final int LOCATIONS_END = 0;

    /**
     * In a location's attributes byte, the rotation takes the low two bits and the type the rest.
     */
    private static final int ROTATION_BITS = 2;

    private static final int ROTATION_MASK = (1 << ROTATION_BITS) - 1;

    /** Rotations an object or overlay can have, a quarter turn apart. */
    public static final int ROTATIONS = 1 << ROTATION_BITS;

    /**
     * Object (location) types the code names one by one; {@link LocKind} sorts the rest. Walls run
     * from 0 to this.
     */
    public static final int LAST_WALL = 3;

    /** Wall decorations: the first, which is the plain one on a wall's face, to the last. */
    public static final int WALL_DECORATION = 4, LAST_WALL_DECORATION = 8;

    public static final int DIAGONAL_WALL = 9;
    public static final int SCENERY = 10;

    /** Scenery turned through 45 degrees. */
    public static final int DIAGONAL_SCENERY = 11;

    public static final int LAST_ROOF = 21;
    public static final int GROUND_DECORATION = 22;

    /** A stored overlay is its index in the floor list plus this; nothing stored is no overlay. */
    public static final int OVERLAY_BASE = 1;

    /**
     * A "smart" number is one byte when below {@link #SMART_ONE_BYTE_LIMIT}, else two, read as a
     * short less {@link #SMART_BIAS}; the most it holds is {@link #SMART_MAX}.
     */
    private static final int SMART_ONE_BYTE_LIMIT = 0x80;

    private static final int SMART_BIAS = 0x8000;

    /**
     * The largest smart. A larger number (an object id gap) is written as a run of these and then
     * the rest, and read back by adding up the run.
     */
    public static final int SMART_MAX = 0x7FFF;

    /** Tiles in a whole region, every plane. */
    public static final int TILES_PER_REGION = PLANES * REGION_TILES * REGION_TILES;

    /**
     * A terrain tile is a run of opcodes ended by {@link #TERRAIN_END} or by {@link
     * #TERRAIN_HEIGHT} and its height byte. Between {@link #FIRST_OVERLAY} and {@link
     * #LAST_OVERLAY} an opcode is the overlay's shape and rotation, followed by the overlay id; up
     * to {@link #LAST_SETTINGS} it is the tile's settings; above that, the underlay.
     */
    public static final int TERRAIN_END = 0;

    public static final int TERRAIN_HEIGHT = 1;
    public static final int FIRST_OVERLAY = 2;
    public static final int LAST_OVERLAY = 49;

    /** A settings opcode is this plus the settings bits. */
    public static final int SETTINGS_BASE = LAST_OVERLAY;

    public static final int LAST_SETTINGS = 81;

    /** A tile's settings bits. Players cannot walk onto a blocked tile. */
    public static final int SETTING_BLOCKED = 1;

    /**
     * The column is a bridge: everything above plane 0 draws one plane lower. Kept only on {@link
     * #BRIDGE_PLANE}, whatever plane it is about.
     */
    public static final int SETTING_BRIDGE = 2;

    /** The tile is also drawn with the plane below it. */
    public static final int SETTING_DRAWN_BELOW = 8;

    /** The tile is not drawn on its own plane. */
    public static final int SETTING_NOT_DRAWN = 16;

    public static final int BRIDGE_PLANE = 1;

    /** An underlay opcode is this plus the underlay's index in the floor list. */
    public static final int UNDERLAY_BASE = LAST_SETTINGS + 1;

    /** Terrain opcodes and overlay ids are shorts in the current format, bytes in the old one. */
    private static final int CURRENT_VALUE_BYTES = CacheBytes.SHORT_BYTES;

    private static final int LEGACY_VALUE_BYTES = Byte.BYTES;

    private MapFormat() {}

    // --- terrain -------------------------------------------------------------------------------

    public static boolean isOverlay(int opcode) {
        return opcode >= FIRST_OVERLAY && opcode <= LAST_OVERLAY;
    }

    public static boolean isSettings(int opcode) {
        return opcode > LAST_OVERLAY && opcode <= LAST_SETTINGS;
    }

    public static int overlayShape(int opcode) {
        return type(opcode - FIRST_OVERLAY);
    }

    public static int overlayRotation(int opcode) {
        return rotation(opcode - FIRST_OVERLAY);
    }

    public static int overlayOpcode(int shape, int rotation) {
        return FIRST_OVERLAY + attributes(shape, rotation);
    }

    /** Bytes of one terrain opcode or overlay id. */
    public static int terrainValueBytes(boolean legacy) {
        return legacy ? LEGACY_VALUE_BYTES : CURRENT_VALUE_BYTES;
    }

    /**
     * Bytes a whole region's terrain takes from the start of [b], every plane, or -1 when it runs
     * out first. [legacy] is the old format, with one-byte opcodes and overlay ids.
     */
    public static int terrainLength(byte[] b, boolean legacy) {
        int width = terrainValueBytes(legacy);
        int p = 0;
        for (int tile = 0; tile < TILES_PER_REGION; tile++) {
            while (true) {
                if (p + width > b.length) return -1;
                int op = legacy ? Byte.toUnsignedInt(b[p]) : CacheBytes.u16(b, p);
                p += width;
                if (op == TERRAIN_END) break;
                if (op == TERRAIN_HEIGHT) {
                    p += Byte.BYTES;
                    break;
                }
                if (op <= LAST_OVERLAY) p += width;
            }
        }
        return p <= b.length ? p : -1;
    }

    // --- a tile in a location stream: plane, x and y in one number -----------------------------

    public static int packTile(int plane, int x, int y) {
        return plane << 2 * TILE_BITS | x << TILE_BITS | y;
    }

    public static int tileX(int packed) {
        return packed >> TILE_BITS & TILE_MASK;
    }

    public static int tileY(int packed) {
        return packed & TILE_MASK;
    }

    public static int tilePlane(int packed) {
        return packed >> 2 * TILE_BITS & PLANE_MASK;
    }

    // --- a location's attributes byte ----------------------------------------------------------

    public static int attributes(int type, int rotation) {
        return type << ROTATION_BITS | rotation;
    }

    public static int type(int attributes) {
        return attributes >> ROTATION_BITS;
    }

    public static int rotation(int attributes) {
        return attributes & ROTATION_MASK;
    }

    // --- regions -------------------------------------------------------------------------------

    /** The region a world coordinate is in, along one axis. */
    public static int region(int world) {
        return world >> TILE_BITS;
    }

    /** A world coordinate's place within its region, along one axis. */
    public static int local(int world) {
        return world & TILE_MASK;
    }

    /** The world coordinate of a region's first tile, along one axis. */
    public static int regionBase(int region) {
        return region << TILE_BITS;
    }

    public static int regionId(int regionX, int regionY) {
        return regionX << REGION_ID_BITS | regionY;
    }

    public static int regionX(int regionId) {
        return regionId >> REGION_ID_BITS;
    }

    public static int regionY(int regionId) {
        return regionId & REGION_MASK;
    }

    /** The region id held in the low bits of a map file's id. */
    public static int regionIdOf(long fileId) {
        return (int) (fileId & (REGION_ID_LIMIT - 1));
    }

    // --- smart numbers -------------------------------------------------------------------------

    /** The smart at [p][0] in [b]; [p][0] moves past it. */
    public static int smart(byte[] b, int[] p) {
        int first = Byte.toUnsignedInt(b[p[0]]);
        if (first < SMART_ONE_BYTE_LIMIT) {
            p[0]++;
            return first;
        }
        int v = CacheBytes.u16(b, p[0]) - SMART_BIAS;
        p[0] += CacheBytes.SHORT_BYTES;
        return v;
    }

    /** A number written as a run of {@link #SMART_MAX}s and the rest. */
    public static int chainedSmart(byte[] b, int[] p) {
        int total = 0;
        int part;
        while ((part = smart(b, p)) == SMART_MAX) total += SMART_MAX;
        return total + part;
    }

    public static void writeSmart(ByteArrayOutputStream out, int v) {
        if (v < SMART_ONE_BYTE_LIMIT) {
            out.write(v);
        } else {
            out.writeBytes(CacheBytes.u16Bytes(v + SMART_BIAS));
        }
    }

    /** [v] as {@link #chainedSmart} reads it. */
    public static void writeChainedSmart(ByteArrayOutputStream out, int v) {
        while (v >= SMART_MAX) {
            writeSmart(out, SMART_MAX);
            v -= SMART_MAX;
        }
        writeSmart(out, v);
    }
}
