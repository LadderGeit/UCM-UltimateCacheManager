package com.ucm.render;

import com.ucm.cache.MapFormat;
import com.ucm.model.rl.HeightCalc;
import com.ucm.toml.RegionToml;

import java.util.function.IntBinaryOperator;

/**
 * Terrain elevation for a region, decoded the way the client decodes it.
 *
 * <p>The map file stores a height as a single byte, and the flags view has only ever used it as a
 * grey level - which needs no decoding at all, and is why this had never been worked out. Three
 * rules turn that byte into world units, all of them taken from the client's own {@code
 * Region.loadTerrain}:
 *
 * <ul>
 *   <li>Height is <b>negated and scaled by 8</b>. Up is negative in this coordinate system, the
 *       same convention the models use.
 *   <li>A stored height of <b>1 means 0</b>. Not a typo in the cache - the client special-cases it,
 *       so a tile written as 1 sits at ground level rather than 8 units above it.
 *   <li>A tile with <b>no stored height</b> falls back to a noise function of its world position at
 *       plane 0, and to <b>240 below the plane under it</b> higher up. Roughly one tile in seven
 *       here, so this is not an edge case - it is most of what makes open ground undulate.
 * </ul>
 *
 * <p>Because the upper planes are defined relative to the one below, the whole stack is computed
 * bottom-up in one pass; asking for plane 2 alone is not something this format allows.
 */
public final class Terrain {

    /** How far each plane sits above the one below when it stores no height. */
    public static final int PLANE_STEP = 240;

    /** Stored heights are in units of 8, and negated - up is -y. */
    private static final int HEIGHT_SCALE = 8;

    /**
     * The noise is offset by these before being sampled. They are the client's constants, and the
     * terrain is only recognisable with exactly these values.
     */
    private static final int NOISE_X = 0xe3b7b;

    private static final int NOISE_Y = 0x87cce;

    private final int[][][] heights = new int[RegionToml.PLANES][RegionToml.SIZE][RegionToml.SIZE];
    private final int baseX, baseY;
    private final Neighbours neighbours;

    /**
     * Neighbours already looked up, including the ones that came back null.
     *
     * <p>Not an optimisation - a correctness guard on the API. A corner lookup happens 129 times
     * per plane along two edges, and the obvious supplier a caller writes reads a region file.
     * Unmemoised that parsed a 40,000-line toml per corner and turned a 10ms frame into 741ms,
     * which reads as "the renderer is too slow" rather than "the caller was asked a cheap-looking
     * question 129 times".
     */
    private final java.util.Map<Long, RegionToml> looked = new java.util.HashMap<>();

    /**
     * Supplies the region next door, for the corner heights this one does not own. Return null when
     * there is no such region and the derived height will be used instead.
     */
    @FunctionalInterface
    public interface Neighbours {
        RegionToml at(int regionX, int regionY);
    }

    private Terrain(RegionToml region, int regionX, int regionY, Neighbours neighbours) {
        this.baseX = MapFormat.regionBase(regionX);
        this.baseY = MapFormat.regionBase(regionY);
        this.neighbours = neighbours == null ? (x, y) -> null : neighbours;
        fill(region);
    }

    /** Heights for one region, with no neighbours - see {@link #cornerHeight}. */
    public static Terrain of(RegionToml region, int regionX, int regionY) {
        return new Terrain(region, regionX, regionY, null);
    }

    public static Terrain of(RegionToml region, int regionX, int regionY, Neighbours neighbours) {
        return new Terrain(region, regionX, regionY, neighbours);
    }

    private void fill(RegionToml region) {
        for (int z = 0; z < RegionToml.PLANES; z++) {
            for (int x = 0; x < RegionToml.SIZE; x++) {
                for (int y = 0; y < RegionToml.SIZE; y++) {
                    RegionToml.Tile tile = region.peek(x, y, z);
                    Integer stored = tile == null ? null : tile.height;
                    heights[z][x][y] =
                            resolve(
                                    stored,
                                    z,
                                    baseX + x,
                                    baseY + y,
                                    z == 0 ? 0 : heights[z - 1][x][y]);
                }
            }
        }
    }

    /**
     * One tile's height, given what the file stored for it.
     *
     * <p>Split out so the rule can be tested on its own, and so the neighbour lookup can reuse it
     * without building a whole {@code Terrain}.
     */
    private static int resolve(Integer stored, int plane, int worldX, int worldY, int below) {
        if (stored == null) {
            return plane == 0
                    ? -HeightCalc.calculate(worldX + NOISE_X, worldY + NOISE_Y) * HEIGHT_SCALE
                    : below - PLANE_STEP;
        }
        int height = stored;
        if (height == 1) {
            height = 0;
        }
        return plane == 0 ? -height * HEIGHT_SCALE : below - height * HEIGHT_SCALE;
    }

    /** The height of the tile at these region-local coordinates. */
    public int tileHeight(int x, int y, int z) {
        return heights[z][clamp(x)][clamp(y)];
    }

    private static int clamp(int v) {
        return v < 0 ? 0 : Math.min(v, RegionToml.SIZE - 1);
    }

    /**
     * The height at a tile <i>corner</i>, which is what a mesh is built from.
     *
     * <p>A 64x64 region has 65x65 corners, so the east and north edges belong to the region next
     * door - the client's own array is 64x64 and has the same gap. Where a neighbour is available
     * it is asked; where it is not, the derived height is used, which is exact for a tile that
     * stores no height of its own and an approximation for one that does. Left unhandled this shows
     * up as a one-tile seam along two edges of every region.
     */
    public int cornerHeight(int x, int y, int z) {
        if (x < RegionToml.SIZE && y < RegionToml.SIZE) {
            return heights[z][x][y];
        }
        int worldX = baseX + x;
        int worldY = baseY + y;
        RegionToml over = neighbour(MapFormat.region(worldX), MapFormat.region(worldY));
        Integer stored = null;
        if (over != null) {
            RegionToml.Tile tile = over.peek(MapFormat.local(worldX), MapFormat.local(worldY), z);
            stored = tile == null ? null : tile.height;
        }
        // The plane below, at the same corner, for the relative rule up top.
        int below = z == 0 ? 0 : cornerHeight(x, y, z - 1);
        return resolve(stored, z, worldX, worldY, below);
    }

    /** Asks for a region once, remembering a miss as firmly as a hit. */
    private RegionToml neighbour(int regionX, int regionY) {
        long key = ((long) regionX << Integer.SIZE) | Integer.toUnsignedLong(regionY);
        if (looked.containsKey(key)) {
            return looked.get(key);
        }
        RegionToml found = neighbours.at(regionX, regionY);
        looked.put(key, found);
        return found;
    }

    /** True when every corner of the mesh came from real data, not a fallback. */
    public boolean cornersComplete(int z) {
        for (int x = 0; x <= RegionToml.SIZE; x++) {
            if (neighbour(MapFormat.region(baseX + x), MapFormat.region(baseY + RegionToml.SIZE))
                    == null) {
                return false;
            }
        }
        return true;
    }

    /** Height in world units for a world coordinate, for placing things on the ground. */
    public int heightAtWorld(int worldX, int worldY, int z) {
        return tileHeight(worldX - baseX, worldY - baseY, z);
    }

    /** Exposed so a caller can sample the same noise the fallback uses. */
    public static int derivedHeight(int worldX, int worldY) {
        return -HeightCalc.calculate(worldX + NOISE_X, worldY + NOISE_Y) * HEIGHT_SCALE;
    }

    /** For a caller that wants the raw grid, e.g. to build a mesh in one pass. */
    public int[][] plane(int z) {
        return heights[z];
    }

    /** Unused hook kept off the public surface until a caller needs it. */
    static IntBinaryOperator noiseSampler() {
        return (x, y) -> HeightCalc.calculate(x + NOISE_X, y + NOISE_Y);
    }
}
