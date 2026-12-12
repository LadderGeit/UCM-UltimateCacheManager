package com.ucm.toml;

import com.ucm.cache.MapFormat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The bits of an object definition a map view needs: what it is called and how many tiles it
 * covers.
 *
 * <p>Footprints matter more than they look. A 2x2 object drawn as one tile puts three quarters of a
 * building in the wrong place, and "the map does not match the game" is exactly the confusion a
 * preview is meant to remove.
 *
 * <p>Definitions are read on demand and cached. A region references a few hundred distinct ids out
 * of tens of thousands of files, so loading the directory up front would cost seconds for nothing.
 *
 * <p>Lookup checks {@code 1_patches} before {@code 0_jagex}, matching how the cache layers resolve
 * - a patched object is the one the game will show.
 */
public final class ObjectDefs {

    private static final Pattern SIZE = Pattern.compile("^size\\s*=\\s*\\[(\\d+)\\s*,\\s*(\\d+)]");
    private static final Pattern NAME = Pattern.compile("^name\\s*=\\s*\"(.*)\"");
    private static final Pattern WALL = Pattern.compile("^wall\\s*=\\s*(\\d+)");
    private static final Pattern CLIP = Pattern.compile("^clip\\s*=\\s*(\\d+)");
    private static final Pattern MAP_ICON = Pattern.compile("^map_icon\\s*=\\s*(\\d+)");

    /** What a map view needs to place and label one object. */
    public static final class Def {
        public String name = "";
        public int width = 1;
        public int height = 1;
        public boolean wall;

        /**
         * Whether the object stops movement. Two by default because that is the server's default,
         * and the cache only writes the field when it is zero - so an absent {@code clip} means
         * "blocks", not "unknown".
         */
        public int clip = 2;

        /**
         * The minimap icon this object puts on the map, or -1 for none.
         *
         * <p>Almost nothing carries one - 9 placements in this whole region - and the ones that do
         * are usually invisible markers standing beside the thing they mark rather than the thing
         * itself. The altar is object 409 and has no icon; the prayer symbol on the minimap is
         * object 2752 sitting next to it, which is a ground decoration with a model nobody looks at
         * and this field set.
         *
         * <p>Which is why they get lost. Move the altar and the icon stays where it was, because
         * nothing in the file says they belong together.
         */
        public int mapIcon = -1;

        /**
         * Whether this object blocks movement when placed with the given loc type.
         *
         * <p>Mirrors the server's own rule in {@code GameObject.clip}, because the server is what
         * actually decides where a player can walk. Type alone is not enough: 19,328 objects in
         * this cache declare {@code clip = 0}, and treating those as solid draws obstructions
         * across ground that is walked over every day.
         */
        public boolean blocks(int type) {
            if (type == MapFormat.GROUND_DECORATION) {
                // Ground decoration blocks only at clip 1, not merely non-zero.
                return clip == 1;
            }
            if (type >= MapFormat.DIAGONAL_WALL || type <= MapFormat.LAST_WALL) {
                return clip != 0;
            }
            // 4 to 8 are wall decorations - a sign hanging on a wall, which the
            // wall behind it already blocks for.
            return false;
        }

        /** Footprint after rotation; odd rotations swap the axes. */
        public int widthAt(int rotation) {
            return (rotation & 1) == 1 ? height : width;
        }

        public int heightAt(int rotation) {
            return (rotation & 1) == 1 ? width : height;
        }
    }

    private static final Def UNKNOWN = new Def();

    private final Path[] roots;
    private final Map<Integer, Def> cache = new HashMap<>();

    private ObjectDefs(Path[] roots) {
        this.roots = roots;
    }

    /** Resolves the object directories from any file inside the toml tree. */
    public static ObjectDefs near(Path anyFileInTomlTree) {
        for (Path at = anyFileInTomlTree; at != null; at = at.getParent()) {
            if (at.getFileName() != null && at.getFileName().toString().equals("toml")) {
                return new ObjectDefs(Layers.dirs(at, "object"));
            }
        }
        return new ObjectDefs(new Path[0]);
    }

    /** Never null: an id with no definition renders as a 1x1 unnamed object. */
    /** A definition just written for [id]: read again when next asked for (see Defs.added). */
    public void forget(int id) {
        cache.remove(id);
    }

    public Def get(int id) {
        Def known = cache.get(id);
        if (known != null) {
            return known;
        }
        Def def = read(id);
        cache.put(id, def);
        return def;
    }

    private Def read(int id) {
        for (Path root : roots) {
            Path file = root.resolve(id + ".toml");
            if (!Files.isRegularFile(file)) {
                continue;
            }
            try {
                Def def = new Def();
                for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                    String trimmed = line.trim();
                    Matcher m = SIZE.matcher(trimmed);
                    if (m.find()) {
                        def.width = Integer.parseInt(m.group(1));
                        def.height = Integer.parseInt(m.group(2));
                        continue;
                    }
                    m = NAME.matcher(trimmed);
                    if (m.find()) {
                        def.name = m.group(1);
                        continue;
                    }
                    m = WALL.matcher(trimmed);
                    if (m.find()) {
                        def.wall = Integer.parseInt(m.group(1)) != 0;
                        continue;
                    }
                    m = CLIP.matcher(trimmed);
                    if (m.find()) {
                        def.clip = Integer.parseInt(m.group(1));
                        continue;
                    }
                    m = MAP_ICON.matcher(trimmed);
                    if (m.find()) {
                        def.mapIcon = Integer.parseInt(m.group(1));
                    }
                }
                return def;
            } catch (Exception ex) {
                return UNKNOWN;
            }
        }
        return UNKNOWN;
    }

    public int cached() {
        return cache.size();
    }
}
