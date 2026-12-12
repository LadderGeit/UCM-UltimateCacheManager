package com.ucm.toml;

import java.util.ArrayList;
import java.util.List;

/**
 * Which tiles an object stands on, and keeping their blocked flags with it.
 *
 * <p>Lives here rather than in the map editor because it rewrites map data: clearing a blocked flag
 * is invisible until somebody walks through a wall that used to be there, and a mistake in it is
 * the kind that ships. Out of the panel it can be tested against a real region without a window
 * open, which is the whole reason it is a class.
 *
 * <h2>What a footprint is</h2>
 *
 * <p>A loc is filed against a single tile, and for anything larger than 1x1 that tile is the
 * south-west corner of a footprint reaching east and north. That is the same reading {@code
 * MapRender} draws its blocking overlay from, and the reason a magic tree's four squares all belong
 * to one entry.
 *
 * <p>Size is taken at the object's rotation: a 2x1 bench turned a quarter is 1x2, and blocking the
 * wrong pair is worse than blocking neither, because it looks done.
 */
public final class Blocking {

    private Blocking() {}

    /**
     * Whether something other than the object being moved still stands here.
     *
     * <p>Injected rather than worked out in here, because answering it means walking the region's
     * locs and reading their definitions, and this class stays free of both so it can be tested
     * with plain numbers.
     */
    public interface Coverage {
        boolean covers(int x, int y, int z);
    }

    /**
     * The tiles {@code loc} covers when filed at {@code x, y}.
     *
     * <p>Clipped to the region, so an object against the edge asks only for tiles that exist.
     * Anything below 1x1 is treated as 1x1 - an object whose definition has not loaded should block
     * the tile it is standing on rather than guess at a size it cannot see.
     *
     * <p>Takes the size already turned, rather than a definition and a rotation. {@code
     * Defs.widthAt} owns that swap and {@code MapRender} reads it the same way; working it out
     * again here would be a second copy of the rule to keep in step.
     */
    public static List<int[]> footprint(int width, int height, int x, int y, int grid) {
        int w = Math.max(1, width);
        int h = Math.max(1, height);
        List<int[]> tiles = new ArrayList<>(w * h);
        for (int dx = 0; dx < w; dx++) {
            for (int dy = 0; dy < h; dy++) {
                int tx = x + dx;
                int ty = y + dy;
                if (tx >= 0 && ty >= 0 && tx < grid && ty < grid) {
                    tiles.add(new int[] {tx, ty});
                }
            }
        }
        return tiles;
    }

    /** Whether any of these tiles carries the blocked flag on that plane. */
    public static boolean anyBlocked(RegionToml region, List<int[]> tiles, int z) {
        if (region == null) {
            return false;
        }
        for (int[] t : tiles) {
            if (region.blocked(t[0], t[1], z)) {
                return true;
            }
        }
        return false;
    }

    /** Sets every tile in a footprint to the same flag. */
    public static void setAll(RegionToml region, List<int[]> tiles, int z, boolean blocked) {
        if (region == null) {
            return;
        }
        for (int[] t : tiles) {
            region.setBlocked(t[0], t[1], z, blocked);
        }
    }

    /**
     * Carries an object's blocked tiles with it when it moves.
     *
     * <p>Only when it had some. The flag is map data rather than something an object owns - the
     * tile inspector says as much - so an object that was never blocked must not arrive somewhere
     * having blocked four tiles nobody asked about. When it was blocked the flags follow, which is
     * the point: nudging a tree one square used to leave an invisible wall behind it and a walkable
     * trunk in front.
     *
     * <p>Tiles the two footprints share keep their flag rather than being cleared and set again, so
     * a one-square nudge never passes through a state where the object is standing on walkable
     * ground.
     *
     * @return true when flags were moved, false when there were none to move
     */
    public static boolean moveWith(
            RegionToml region,
            int width,
            int height,
            int fromX,
            int fromY,
            int fromZ,
            int toX,
            int toY,
            int toZ,
            int grid) {
        return moveWith(region, width, height, fromX, fromY, fromZ, toX, toY, toZ, grid, null);
    }

    /**
     * The same, leaving behind any tile something else is still standing on.
     *
     * <p>Two objects can share a square - a wall through a tree's canopy, a stall against a fence -
     * and both may be why it was blocked. Moving one away used to clear the flag regardless, which
     * takes the other object's collision with it and leaves a hole nobody can see. Asking first
     * costs a scan of the plane and turns a silent wrong answer into no answer at all.
     *
     * <p>Deliberately conservative: <em>any</em> other object on the tile keeps the flag, not only
     * ones whose definition blocks. The flag is placed by hand and nothing records why, so there is
     * no way to tell which object it was meant for - and of the two ways to be wrong, leaving a
     * flag that can be cleared in one click beats dropping one that is invisible until somebody
     * walks through it.
     *
     * @param others null to clear the whole origin footprint, as before
     */
    public static boolean moveWith(
            RegionToml region,
            int width,
            int height,
            int fromX,
            int fromY,
            int fromZ,
            int toX,
            int toY,
            int toZ,
            int grid,
            Coverage others) {
        if (region == null) {
            return false;
        }
        List<int[]> was = footprint(width, height, fromX, fromY, grid);
        if (!anyBlocked(region, was, fromZ)) {
            return false;
        }
        List<int[]> now = footprint(width, height, toX, toY, grid);
        for (int[] t : was) {
            boolean stillUnderIt = fromZ == toZ && covers(now, t[0], t[1]);
            boolean heldByAnother = others != null && others.covers(t[0], t[1], fromZ);
            if (!stillUnderIt && !heldByAnother) {
                region.setBlocked(t[0], t[1], fromZ, false);
            }
        }
        setAll(region, now, toZ, true);
        return true;
    }

    public static boolean covers(List<int[]> tiles, int x, int y) {
        for (int[] t : tiles) {
            if (t[0] == x && t[1] == y) {
                return true;
            }
        }
        return false;
    }
}
