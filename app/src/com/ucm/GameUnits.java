package com.ucm;

/**
 * The units the game client measures in, named once for every file that converts them: tiles,
 * scales, angles and face transparency. Packed colours are {@link com.ucm.item.RsHsl}'s.
 */
public final class GameUnits {
    /** Model units along one side of a tile. */
    public static final int TILE = 128;

    /** A model, npc or object scale of this many 128ths draws it life size. */
    public static final int LIFE_SIZE = 128;

    /** Angle units in a full turn. */
    public static final int FULL_TURN = 2048;

    /** Angle units in a quarter turn, one object rotation. */
    public static final int QUARTER_TURN = FULL_TURN / 4;

    /** The client's sine and cosine tables are fixed point with this many fraction bits. */
    public static final int TRIG_SHIFT = 16;

    /** A face transparency of this hides the face; 0 is opaque. */
    public static final int FULLY_CLEAR = 0xFF;

    /** Coordinates in a point, corners in a face, texture coordinates in a corner. */
    public static final int AXES = 3;

    public static final int CORNERS = 3;
    public static final int UV = 2;

    private GameUnits() {}

    /** A scale in 128ths as a factor; zero or less means life size, as the client reads it. */
    public static double scale(int scale) {
        return (scale <= 0 ? LIFE_SIZE : scale) / (double) LIFE_SIZE;
    }

    /**
     * An angle in the game's units as radians. Divided first, as the renderers always did: a
     * precomputed step rounds differently in the last bit and can move a pixel.
     */
    public static double radians(int angle) {
        return angle / (double) FULL_TURN * 2 * Math.PI;
    }
}
