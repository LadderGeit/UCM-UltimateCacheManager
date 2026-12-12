package com.ucm.render;

import com.ucm.GameUnits;
import com.ucm.cache.MapFormat;

import java.util.ArrayList;
import java.util.List;

/**
 * Where a partly-overlaid tile is split, as a line rather than a bitmap.
 *
 * <p>The client ships eight tile shapes, each of which cuts the tile in two - grass on one side of
 * a straight line, water or path on the other. Its own generators rasterise that line into a mask,
 * because the map images they were written for draw a tile as four pixels and a mask is the natural
 * form there.
 *
 * <p>On a surface where a tile is tens of pixels across, a mask is the wrong form entirely: every
 * riverbank comes out as a staircase, and no resolution fixes it - a finer mask only makes finer
 * teeth. The line is what the shape actually is, and clipping the tile against it gives an edge
 * that is straight at any zoom.
 *
 * <p>The table below is that line for each of the eight shapes at each of the four rotations, as
 * {@code A*u + B*v >= C} over the unit tile. It was not transcribed from anywhere - the client's
 * generators are all plain half-plane tests, so the lines were recovered from the masks they
 * produce and then snapped to integers. {@code TileShapeTests} checks all thirty-two against the
 * generators at 257 samples a side, where they agree on every one of the 66,049 cells.
 */
public final class TileShapes {

    /**
     * {@code A, B, C} per shape and rotation, doubled where a half is needed so every coefficient
     * stays an integer.
     */
    private static final int[][][] LINES = {
        {{-1, -1, -1}, {-1, 1, 0}, {1, 1, 1}, {1, -1, 0}},
        {{-2, 1, 0}, {1, 2, 2}, {2, -1, 1}, {-1, -2, -1}},
        {{2, 1, 2}, {1, -2, 0}, {-2, -1, -1}, {-1, 2, 1}},
        {{2, -1, 0}, {-1, -2, -2}, {-2, 1, -1}, {1, 2, 1}},
        {{-2, -1, -2}, {-1, 2, 0}, {2, 1, 1}, {1, -2, -1}},
        {{-2, 0, -1}, {0, 2, 1}, {2, 0, 1}, {0, -2, -1}},
        {{-2, -2, -1}, {-2, 2, 1}, {2, 2, 3}, {2, -2, 1}},
        {{2, 2, 1}, {2, -2, -1}, {-2, -2, -3}, {-2, 2, -1}},
    };

    private TileShapes() {}

    /**
     * The dividing line for a shape, or null if there is no such shape.
     *
     * @param shape 1 to 8, the same numbering the mask table uses
     * @param rotation 0 to 3
     */
    public static int[] line(int shape, int rotation) {
        if (shape < 1 || shape > LINES.length || rotation < 0 || rotation >= MapFormat.ROTATIONS) {
            return null;
        }
        return LINES[shape - 1][rotation];
    }

    /**
     * The part of the tile on one side of the line, as a polygon in tile coordinates - {@code u}
     * east, {@code v} north, both 0 to 1.
     *
     * <p>Sutherland-Hodgman against a single edge, which for a convex subject is exact and gives
     * back three to five points. Returns an empty array when the line misses the tile entirely and
     * that side is empty.
     *
     * @param overlay which side to keep - true for the half the overlay covers
     */
    public static double[][] clip(int[] line, boolean overlay) {
        if (line == null) {
            return new double[0][];
        }
        double sign = overlay ? 1 : -1;
        double[][] square = {{0, 0}, {1, 0}, {1, 1}, {0, 1}};
        List<double[]> out = new ArrayList<>();
        for (int i = 0; i < square.length; i++) {
            double[] from = square[i];
            double[] to = square[(i + 1) % square.length];
            double dFrom = sign * (line[0] * from[0] + line[1] * from[1] - line[2]);
            double dTo = sign * (line[0] * to[0] + line[1] * to[1] - line[2]);
            if (dFrom >= 0) {
                out.add(from);
            }
            // Strictly opposite signs only: a corner exactly on the line is
            // already in the list and must not be added a second time.
            if (dFrom > 0 && dTo < 0 || dFrom < 0 && dTo > 0) {
                double t = dFrom / (dFrom - dTo);
                out.add(
                        new double[] {
                            from[0] + t * (to[0] - from[0]), from[1] + t * (to[1] - from[1])
                        });
            }
        }
        return out.size() < GameUnits.CORNERS ? new double[0][] : out.toArray(new double[0][]);
    }
}
