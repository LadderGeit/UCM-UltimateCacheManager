package com.ucm.render;

import java.util.ArrayList;
import java.util.List;

/**
 * The corner heights that make a block of tiles an even slope.
 *
 * <p>The thing that makes stairs hard to get right by hand: a tile stores only its <b>south-west
 * corner</b>, and the client stands you at a blend of the four corners around you. A ramp is
 * therefore a grid of corners, one wider and one longer than the tiles it covers - and the extra
 * row and column belong to the tiles <em>next to</em> the selection. Raising only the selected
 * tiles leaves the slope out by one tile on two sides, which is the "it goes up before I reach the
 * steps on one side and not the other" that sends people here.
 *
 * <p>Heights are world units, up negative, the same as {@link Terrain}. Every height lands on a
 * whole stored step, because a height the file cannot hold would round differently on every tile
 * when it was written.
 */
public final class Ramp {

    /** One stored height step. */
    public static final int STEP = 8;

    /** The way you walk to go <em>up</em>. */
    public enum Direction {
        NORTH("North"),
        EAST("East"),
        SOUTH("South"),
        WEST("West");

        public final String label;

        Direction(String label) {
            this.label = label;
        }

        public boolean alongY() {
            return this == NORTH || this == SOUTH;
        }
    }

    /** A corner to write: the tile at {@code x, y} owns it. */
    public record Corner(int x, int y, int height) {}

    private Ramp() {}

    /**
     * The corners for a ramp over tiles {@code x0..x1} by {@code y0..y1}.
     *
     * @param bottom world height at the low edge
     * @param top world height at the high edge
     * @return every corner from the low edge to the high edge, including the column east of the
     *     tiles and the row north of them
     */
    public static List<Corner> corners(
            int x0, int y0, int x1, int y1, Direction direction, int bottom, int top) {
        int length = direction.alongY() ? y1 - y0 + 1 : x1 - x0 + 1;
        List<Corner> out = new ArrayList<>((x1 - x0 + 2) * (y1 - y0 + 2));
        for (int cx = x0; cx <= x1 + 1; cx++) {
            for (int cy = y0; cy <= y1 + 1; cy++) {
                // How many tiles up from the low edge this corner sits.
                int k =
                        switch (direction) {
                            case NORTH -> cy - y0;
                            case SOUTH -> y1 + 1 - cy;
                            case EAST -> cx - x0;
                            case WEST -> x1 + 1 - cx;
                        };
                out.add(new Corner(cx, cy, snap(bottom + (top - bottom) * k / (double) length)));
            }
        }
        return out;
    }

    /** Onto the nearest height the format can store. */
    static int snap(double height) {
        return (int) Math.round(height / STEP) * STEP;
    }
}
