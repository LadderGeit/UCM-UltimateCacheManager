package com.ucm.toml;

import com.ucm.cache.MapFormat;

import java.util.ArrayList;
import java.util.List;

/**
 * What the client can actually hold on one tile.
 *
 * <p>A tile is not a list of objects. The client gives it one wall, one wall decoration, one ground
 * decoration and a handful of scenery, and a map asking for two of any of the single ones cannot be
 * represented at all. It does not degrade, and it does not warn: map loading throws an assertion,
 * the scene never arrives, and the client dies on login with a null array and a stack trace
 * pointing at none of this.
 *
 * <p>Which is how it was found. Nine tiles at home ended up with two ground decorations each - an
 * object dropped onto tiles that already carried one - and the region became unloadable. Everything
 * about the file was otherwise valid: the ids existed, the types had models, the terrain encoded
 * and round-tripped. Nothing but this rule says it is wrong.
 *
 * <p>So the rule lives here, where the editor can ask before writing a region that cannot be
 * opened.
 */
public final class TileSlots {

    /** Where a placement goes on the tile. */
    public enum Slot {
        /** One per tile. Types 0-3. */
        WALL,
        /** One per tile. Types 4-8. */
        WALL_DECORATION,
        /** One per tile. Type 22. */
        GROUND_DECORATION,
        /** Several per tile, which is why scenery can stack. Everything else. */
        SCENERY;

        public boolean single() {
            return this != SCENERY;
        }

        public String label() {
            switch (this) {
                case WALL:
                    return "wall";
                case WALL_DECORATION:
                    return "wall decoration";
                case GROUND_DECORATION:
                    return "ground decoration";
                default:
                    return "scenery";
            }
        }
    }

    private TileSlots() {}

    /**
     * Which slot an object type occupies.
     *
     * <p>The same split {@code Locs3D.kindOf} draws for rendering, named for what the tile can hold
     * rather than for what it looks like - the two questions have the same answer and only this one
     * has a client assertion behind it.
     */
    public static Slot slotOf(int type) {
        if (type <= MapFormat.LAST_WALL) {
            return Slot.WALL;
        }
        if (type <= MapFormat.LAST_WALL_DECORATION) {
            return Slot.WALL_DECORATION;
        }
        if (type == MapFormat.GROUND_DECORATION) {
            return Slot.GROUND_DECORATION;
        }
        return Slot.SCENERY;
    }

    /** One tile the client could not load, and what is fighting over it. */
    public static final class Clash {
        public final int x;
        public final int y;
        public final int plane;
        public final Slot slot;
        public final List<Integer> ids;

        Clash(int x, int y, int plane, Slot slot, List<Integer> ids) {
            this.x = x;
            this.y = y;
            this.plane = plane;
            this.slot = slot;
            this.ids = ids;
        }

        @Override
        public String toString() {
            return x
                    + ","
                    + y
                    + " plane "
                    + plane
                    + ": "
                    + ids.size()
                    + " "
                    + slot.label()
                    + "s ("
                    + ids
                    + ")";
        }
    }

    /**
     * Whether one more object of this type would overfill the tile.
     *
     * <p>For asking before placing, so the answer arrives while there is still something to do
     * about it.
     */
    public static boolean wouldClash(RegionToml.Tile tile, int type) {
        Slot slot = slotOf(type);
        if (tile == null || !slot.single()) {
            return false;
        }
        for (RegionToml.Loc loc : tile.objects) {
            if (slotOf(loc.type()) == slot) {
                return true;
            }
        }
        return false;
    }

    /**
     * Every tile in a region the client could not load.
     *
     * <p>Checked over the whole region rather than only where something was just placed, because a
     * clash can also arrive by pasting, by dragging one object onto another, or from a file
     * somebody else wrote.
     */
    public static List<Clash> clashes(RegionToml region, int grid, int planes) {
        List<Clash> out = new ArrayList<>();
        if (region == null) {
            return out;
        }
        for (int z = 0; z < planes; z++) {
            for (int x = 0; x < grid; x++) {
                for (int y = 0; y < grid; y++) {
                    RegionToml.Tile tile = region.peek(x, y, z);
                    if (tile == null || tile.objects.size() < 2) {
                        continue;
                    }
                    for (Slot slot : Slot.values()) {
                        if (!slot.single()) {
                            continue;
                        }
                        List<Integer> ids = new ArrayList<>();
                        for (RegionToml.Loc loc : tile.objects) {
                            if (slotOf(loc.type()) == slot) {
                                ids.add(loc.id);
                            }
                        }
                        if (ids.size() > 1) {
                            out.add(new Clash(x, y, z, slot, ids));
                        }
                    }
                }
            }
        }
        return out;
    }
}
