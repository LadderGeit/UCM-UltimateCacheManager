package com.ucm.cache;

/**
 * What an object's type makes it: types 0 to 3 are walls, 4 to 8 wall decorations, 9 the diagonal
 * wall, 10 and 11 scenery, 12 to 21 roofs and 22 the ground decoration.
 */
public enum LocKind {
    WALL("wall", MapFormat.LAST_WALL),
    WALL_DECORATION("wall decoration", MapFormat.LAST_WALL_DECORATION),
    SCENERY("scenery", MapFormat.DIAGONAL_SCENERY),
    ROOF("roof", MapFormat.LAST_ROOF),
    GROUND_DECORATION("ground decoration", MapFormat.GROUND_DECORATION);

    /** What the World Editor calls it. */
    public final String label;

    /** The highest type of this kind; each kind runs on from the one before it. */
    private final int lastType;

    LocKind(String label, int lastType) {
        this.label = label;
        this.lastType = lastType;
    }

    /** The kind of an object type; anything past the last known type counts as decoration. */
    public static LocKind of(int type) {
        if (type == MapFormat.DIAGONAL_WALL) return WALL;
        for (LocKind kind : values()) {
            if (type <= kind.lastType) return kind;
        }
        return GROUND_DECORATION;
    }
}
