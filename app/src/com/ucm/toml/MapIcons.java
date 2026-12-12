package com.ucm.toml;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Which object a minimap icon belongs to, so it stops being left behind.
 *
 * <h2>The problem</h2>
 *
 * <p>A minimap icon is usually not the thing it marks. The altar is object 409 and carries no icon
 * at all; the prayer symbol on the minimap is object 2752 standing beside it - a ground decoration
 * whose model nobody ever looks at, with {@code map_icon = 21} set on it. The two are related only
 * by being on neighbouring tiles, and nothing in the region file says so.
 *
 * <p>So moving the altar leaves the icon where it was. In this cache's home region the altar sits
 * at 3112, 3506 and its icon at 3114, 3500 - six tiles adrift, pointing at empty paving. The icon
 * is invisible in the editor, being a decoration drawn under whatever else is on the tile, so there
 * is nothing to notice and nothing to drag.
 *
 * <h2>What this is</h2>
 *
 * <p>A table saying icon 2752 belongs to object 409. Written per object id rather than per
 * placement, because the relationship is a fact about the two objects and holds everywhere either
 * of them is used - link it once and every altar in every region is covered.
 *
 * <p>Kept beside the app's other derived data rather than in the cache. It is not something the
 * game reads, and writing it into a region file would put a private note in a file the server
 * parses.
 */
public final class MapIcons {

    private static final String NPC_PREFIX = "npc:";

    /**
     * What an icon can belong to.
     *
     * <p>Not everything an icon marks is an object. A slayer symbol belongs to the slayer master
     * standing under it, and a master is an npc spawn in a different file entirely - so an icon
     * table that only knew about objects could describe half the icons on a map and had nothing to
     * say about the rest.
     */
    public enum Kind {
        OBJECT,
        NPC;
    }

    /** An icon's owner: which kind of thing, and which one. */
    public static final class Owner {
        public final Kind kind;
        public final int id;

        public Owner(Kind kind, int id) {
            this.kind = kind;
            this.id = id;
        }

        public String label() {
            return (kind == Kind.NPC ? "npc #" : "#") + id;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Owner o && o.kind == kind && o.id == id;
        }

        @Override
        public int hashCode() {
            return kind.ordinal() * 31 + id;
        }

        @Override
        public String toString() {
            return label();
        }
    }

    /**
     * Where an owner actually stands, nearest to a point.
     *
     * <p>Supplied by the caller because the two kinds live in different places - objects on the
     * region's tiles, npcs in the server's spawn json - and this class has no business knowing
     * about either. It is the same reason {@code Blocking} takes its coverage check rather than
     * working it out.
     *
     * @return the tile, or null when the owner is not in this region
     */
    public interface Locator {
        int[] find(Owner owner, int nearX, int nearY, int plane);
    }

    /** icon object id to the thing it marks. */
    private final Map<Integer, Owner> owners = new LinkedHashMap<>();

    private final Path store;

    private MapIcons(Path store) {
        this.store = store;
    }

    /** Where one cache's links live. */
    public static Path storeFor(Path tomlRoot) {
        String key = Integer.toHexString(String.valueOf(tomlRoot).hashCode());
        return Path.of(
                System.getProperty("user.home"), ".ucm", "links", "mapicons-" + key + ".toml");
    }

    public static MapIcons read(Path tomlRoot) {
        MapIcons out = new MapIcons(tomlRoot == null ? null : storeFor(tomlRoot));
        if (out.store == null || !Files.isRegularFile(out.store)) {
            return out;
        }
        try {
            for (String line : Files.readAllLines(out.store, StandardCharsets.UTF_8)) {
                String text = line.trim();
                if (text.isEmpty() || text.startsWith("#")) {
                    continue;
                }
                int eq = text.indexOf('=');
                if (eq <= 0) {
                    continue;
                }
                try {
                    // "2752 = 409" is an object, the shape this file had before
                    // npcs could be owners; "2752 = npc:1234" is an npc. Old
                    // files keep working without being rewritten.
                    String value = text.substring(eq + 1).trim();
                    Kind kind = Kind.OBJECT;
                    if (value.startsWith(NPC_PREFIX)) {
                        kind = Kind.NPC;
                        value = value.substring(NPC_PREFIX.length()).trim();
                    }
                    out.owners.put(
                            Integer.parseInt(text.substring(0, eq).trim()),
                            new Owner(kind, Integer.parseInt(value)));
                } catch (NumberFormatException ignored) {
                    // A malformed row costs one link, not the file.
                }
            }
        } catch (IOException ignored) {
            // Unreadable reads as empty: links are a convenience, and refusing
            // to open a region because one could not be read would not be.
        }
        return out;
    }

    /** Failure is silent for the same reason it is on the way in. */
    public void save() {
        if (store == null) {
            return;
        }
        StringBuilder out = new StringBuilder();
        out.append("# Minimap icon links, written by the map editor.\n");
        out.append("# <icon object id> = <object id>, or npc:<npc id>\n");
        for (Map.Entry<Integer, Owner> e : owners.entrySet()) {
            out.append(e.getKey())
                    .append(" = ")
                    .append(e.getValue().kind == Kind.NPC ? "npc:" : "")
                    .append(e.getValue().id)
                    .append('\n');
        }
        try {
            Files.createDirectories(store.getParent());
            Files.writeString(store, out.toString(), StandardCharsets.UTF_8);
        } catch (IOException ignored) {
            // Derived data. Losing it costs the links, not the map.
        }
    }

    /** What an icon belongs to, or null when nothing has been said. */
    public Owner ownerOf(int iconId) {
        return owners.get(iconId);
    }

    public void link(int iconId, Owner owner) {
        owners.put(iconId, owner);
    }

    public void unlink(int iconId) {
        owners.remove(iconId);
    }

    public Map<Integer, Owner> all() {
        return new LinkedHashMap<>(owners);
    }

    // --- finding the ones that wandered off ----------------------------------

    /** A placed icon and the owner it is supposed to be standing next to. */
    public static final class Stray {
        public final int x;
        public final int y;
        public final int plane;
        public final int iconId;
        public final Owner owner;

        /** Where the owner actually is, or null when the region has none. */
        public final int[] ownerAt;

        Stray(int x, int y, int plane, int iconId, Owner owner, int[] ownerAt) {
            this.x = x;
            this.y = y;
            this.plane = plane;
            this.iconId = iconId;
            this.owner = owner;
            this.ownerAt = ownerAt;
        }

        public boolean ownerMissing() {
            return ownerAt == null;
        }
    }

    /**
     * How far an icon may sit from what it marks before it counts as lost.
     *
     * <p>One tile is too strict - an icon often sits beside a two-by-two rather than on it - and a
     * whole region is no answer at all. Three tiles covers every correctly placed pair in this
     * cache's home region and still catches the altar's icon, which had drifted six.
     */
    public static final int NEAR = 3;

    /**
     * Every linked icon in a region that is not standing by its owner.
     *
     * <p>Only icons that have been linked. An unlinked one is not wrong, it is unknown, and
     * reporting every icon in a region as suspect would train whoever sees it to ignore the
     * warning.
     */
    public List<Stray> strays(RegionToml region, int grid, int planes, Locator locator) {
        List<Stray> out = new ArrayList<>();
        if (region == null || owners.isEmpty()) {
            return out;
        }
        for (int z = 0; z < planes; z++) {
            for (int x = 0; x < grid; x++) {
                for (int y = 0; y < grid; y++) {
                    RegionToml.Tile tile = region.peek(x, y, z);
                    if (tile == null) {
                        continue;
                    }
                    for (RegionToml.Loc loc : tile.objects) {
                        Owner owner = ownerOf(loc.id);
                        if (owner == null) {
                            continue;
                        }
                        int[] at =
                                locator == null
                                        ? placementOf(region, owner.id, x, y, z, grid)
                                        : locator.find(owner, x, y, z);
                        if (at == null
                                || Math.abs(at[0] - x) > NEAR
                                || Math.abs(at[1] - y) > NEAR) {
                            out.add(new Stray(x, y, z, loc.id, owner, at));
                        }
                    }
                }
            }
        }
        return out;
    }

    /**
     * The owner's placement closest to a point on the same plane, or null.
     *
     * <p>Public because reuniting an icon with its object needs it as much as noticing they came
     * apart does.
     */
    public static int[] placementOf(RegionToml region, int ownerId, int x, int y, int z, int grid) {
        return nearest(region, ownerId, x, y, z, grid);
    }

    private static int[] nearest(RegionToml region, int ownerId, int x, int y, int z, int grid) {
        int[] best = null;
        int bestDistance = Integer.MAX_VALUE;
        for (int ox = 0; ox < grid; ox++) {
            for (int oy = 0; oy < grid; oy++) {
                RegionToml.Tile tile = region.peek(ox, oy, z);
                if (tile == null) {
                    continue;
                }
                for (RegionToml.Loc loc : tile.objects) {
                    if (loc.id != ownerId) {
                        continue;
                    }
                    int distance = Math.max(Math.abs(ox - x), Math.abs(oy - y));
                    if (distance < bestDistance) {
                        bestDistance = distance;
                        best = new int[] {ox, oy};
                    }
                }
            }
        }
        return best;
    }

    /**
     * The icons standing with an owner at a tile, so a move can take them along.
     *
     * <p>Anything linked to {@code ownerId} and within {@link #NEAR} of the tile the owner is
     * leaving. Returned with their tiles, because moving one means taking it off the tile it is on
     * and putting it on another.
     */
    public List<int[]> companionsOf(RegionToml region, Owner owner, int x, int y, int z, int grid) {
        List<int[]> out = new ArrayList<>();
        if (region == null || owners.isEmpty()) {
            return out;
        }
        for (int ix = Math.max(0, x - NEAR); ix <= Math.min(grid - 1, x + NEAR); ix++) {
            for (int iy = Math.max(0, y - NEAR); iy <= Math.min(grid - 1, y + NEAR); iy++) {
                RegionToml.Tile tile = region.peek(ix, iy, z);
                if (tile == null) {
                    continue;
                }
                for (RegionToml.Loc loc : tile.objects) {
                    if (owner.equals(ownerOf(loc.id))) {
                        out.add(new int[] {ix, iy, loc.id});
                    }
                }
            }
        }
        return out;
    }
}
