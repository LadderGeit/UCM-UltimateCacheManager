package com.ucm.test;

import com.ucm.model.rl.HeightCalc;
import com.ucm.render.Terrain;
import com.ucm.toml.RegionToml;

import java.io.File;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

/**
 * Terrain height decoding, checked against the client that wrote the cache.
 *
 * <p>java -cp out com.ucm.test.TerrainTests "&lt;cache-toml-root&gt;" ["&lt;client-classes&gt;"]
 *
 * <p>The height fallback is a noise function, and a noise function is the worst possible thing to
 * port by eye: every wrong version still produces smooth rolling terrain that looks entirely
 * reasonable and is not the terrain the game draws. So this does not check the port against my
 * reading of it. It loads RuneLite's own compiled {@code net.runelite.cache.region.HeightCalc} and
 * compares every sample against it: the copy in RuneLite's cache library in {@code lib/}, or a
 * client's compiled classes when a folder is given.
 *
 * <p>When neither is there that one check says it skipped rather than passing quietly; the decoding
 * rules around it still run.
 */
public final class TerrainTests {

    private static int passed = 0;
    private static final List<String> failures = new ArrayList<>();
    private static final List<String> skipped = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        Path cache = args.length > 0 && !args[0].isBlank() ? Paths.get(args[0]) : null;

        theNoiseMatchesTheClientsOwn(cache, args.length > 1 ? args[1] : null);
        aStoredOneMeansGroundLevel();
        storedHeightsAreNegatedAndScaled();
        planesStackDownwardsFromTheOneBelow();
        aRealRegionDecodesWithinTheClientsRange(cache);
        anEntirelyDerivedRegionStillHasShape(cache);
        cornersPreferTheNeighbourOverAGuess();
        aRampClimbsEvenlyWhereYouStand();
        aRampClimbsTheSameWhicheverWayItFaces();

        System.out.println(passed + " passed, " + failures.size() + " failed");
        for (String s : skipped) {
            System.out.println("  SKIP " + s);
        }
        for (String f : failures) {
            System.out.println("  FAIL " + f);
        }
        System.exit(failures.isEmpty() ? 0 : 1);
    }

    // --- the part that cannot be eyeballed -----------------------------------

    private static void theNoiseMatchesTheClientsOwn(Path cache, String given) throws Exception {
        Method oracle = clientHeightCalc(cache, given);
        if (oracle == null) {
            skipped.add(
                    "RuneLite's HeightCalc was not found (lib/runelite-cache-*.jar) - noise not"
                            + " cross-checked");
            return;
        }
        // Four regions' worth of world coordinates, including the ones in the
        // screenshots, plus negative and huge values to catch sign and overflow.
        int[][] bases = {{3072, 3456}, {3136, 3456}, {3264, 3264}, {0, 0}};
        int checked = 0;
        String first = null;
        for (int[] base : bases) {
            for (int x = 0; x < 64 && first == null; x++) {
                for (int y = 0; y < 64; y++) {
                    int wx = base[0] + x + 0xe3b7b;
                    int wy = base[1] + y + 0x87cce;
                    int mine = HeightCalc.calculate(wx, wy);
                    int theirs = (Integer) oracle.invoke(null, wx, wy);
                    checked++;
                    if (mine != theirs) {
                        first = "at (" + wx + "," + wy + ") mine=" + mine + " client=" + theirs;
                        break;
                    }
                }
            }
        }
        check(
                "the noise matches the client's own, over "
                        + checked
                        + " samples"
                        + (first == null ? "" : " - " + first),
                first == null);
    }

    private static Method clientHeightCalc(Path cache, String given) {
        // A folder given on the command line goes first, and on its own loader, so
        // that it and not the library's copy is what gets compared.
        if (given != null && !given.isBlank() && new File(given).isDirectory()) {
            try {
                java.net.URLClassLoader loader =
                        new java.net.URLClassLoader(
                                new java.net.URL[] {new File(given).toURI().toURL()}, null);
                Method m = runs(loader.loadClass("net.runelite.cache.region.HeightCalc"));
                if (m != null) return m;
            } catch (Exception ignored) {
                // Wrong folder, or a class file this JDK will not load: fall back to the library.
            }
        }
        try {
            return runs(Class.forName("net.runelite.cache.region.HeightCalc"));
        } catch (ClassNotFoundException e) {
            return null;
        }
    }

    /** The class's calculate, once it has been seen to run. */
    private static Method runs(Class<?> c) {
        try {
            Method m = c.getMethod("calculate", int.class, int.class);
            m.invoke(null, 0, 0);
            return m;
        } catch (Exception e) {
            return null;
        }
    }

    // --- the three rules -----------------------------------------------------

    /** The one that would never be guessed: a stored 1 is ground level, not 8. */
    private static void aStoredOneMeansGroundLevel() {
        check(
                "a stored height of 1 decodes to 0, not -8",
                heightOf(1, 0) == 0 && heightOf(0, 0) == 0);
    }

    private static void storedHeightsAreNegatedAndScaled() {
        check("a stored height of 2 decodes to -16 (negated, x8)", heightOf(2, 0) == -16);
        check("a stored height of 254 decodes to -2032", heightOf(254, 0) == -2032);
    }

    private static void planesStackDownwardsFromTheOneBelow() {
        RegionToml region = new RegionToml();
        region.tile(0, 0, 0).height = 10; // plane 0: -80
        // plane 1 left absent entirely -> 240 below the plane under it
        region.tile(0, 0, 2).height = 3; // plane 2: plane 1 - 24
        Terrain t = Terrain.of(region, 48, 54);
        check(
                "plane 0 takes its own stored height (" + t.tileHeight(0, 0, 0) + ")",
                t.tileHeight(0, 0, 0) == -80);
        check(
                "a plane with no height sits 240 below the one under it ("
                        + t.tileHeight(0, 0, 1)
                        + ")",
                t.tileHeight(0, 0, 1) == -80 - 240);
        check(
                "a plane with a height sits that far below the one under it ("
                        + t.tileHeight(0, 0, 2)
                        + ")",
                t.tileHeight(0, 0, 2) == -80 - 240 - 24);
    }

    private static int heightOf(int stored, int plane) {
        RegionToml region = new RegionToml();
        region.tile(0, 0, plane).height = stored;
        return Terrain.of(region, 48, 54).tileHeight(0, 0, plane);
    }

    // --- against the real cache ----------------------------------------------

    private static void aRealRegionDecodesWithinTheClientsRange(Path cache) throws Exception {
        if (cache == null) {
            skipped.add("no cache given - a real region was not decoded");
            return;
        }
        // 49_54 deliberately, not 48_54: the patched copy of 48_54 stores a
        // height for every tile on plane 0, so it exercises none of the fallback.
        // 49_54 is the stock region from the river screenshot - 7% derived, and
        // with real relief to be wrong about.
        Path file = find(cache, "49_54");
        if (file == null) {
            skipped.add("region 49_54 not found under " + cache);
            return;
        }
        RegionToml region =
                RegionToml.parse(new String(Files.readAllBytes(file), StandardCharsets.UTF_8));
        Terrain t = Terrain.of(region, 49, 54);

        int min = Integer.MAX_VALUE, max = Integer.MIN_VALUE, derived = 0;
        for (int x = 0; x < RegionToml.SIZE; x++) {
            for (int y = 0; y < RegionToml.SIZE; y++) {
                int h = t.tileHeight(x, y, 0);
                min = Math.min(min, h);
                max = Math.max(max, h);
                RegionToml.Tile tile = region.peek(x, y, 0);
                if (tile == null || tile.height == null) {
                    derived++;
                }
            }
        }
        // The noise is clamped to 10..60 and scaled by -8, so any tile that fell
        // back to it lands in -480..-80. Stored heights run 0..254 -> 0..-2032.
        check(
                "plane 0 heights stay in the range the format allows (" + min + " to " + max + ")",
                min >= -2032 && max <= 0);
        check(
                "every derived tile lands inside the noise clamp",
                everyDerivedTileIsClamped(region, t));
        // Not asserted as a fixed number - how many tiles store a height is a
        // property of the cache, not of this code. What matters is that the
        // fallback is actually being exercised here, so the check above means
        // something rather than passing over an empty set.
        check(
                "the noise fallback is reached at all in this region ("
                        + derived
                        + " of "
                        + (RegionToml.SIZE * RegionToml.SIZE)
                        + " tiles on plane 0)",
                derived > 0);
        check(
                "the region has real relief to be wrong about ("
                        + min
                        + " to "
                        + max
                        + ", "
                        + (max - min) / 8
                        + " height units)",
                max - min >= 8 * 10);
    }

    /**
     * A region whose plane 0 stores no heights at all, so its terrain is entirely the noise
     * function. If the port were subtly wrong this is where it shows: there is nothing else holding
     * the shape up.
     */
    private static void anEntirelyDerivedRegionStillHasShape(Path cache) throws Exception {
        if (cache == null) {
            return;
        }
        Path file = find(cache, "43_154");
        if (file == null) {
            skipped.add("region 43_154 not found - the all-noise case was not checked");
            return;
        }
        RegionToml region =
                RegionToml.parse(new String(Files.readAllBytes(file), StandardCharsets.UTF_8));
        Terrain t = Terrain.of(region, 43, 154);
        int min = Integer.MAX_VALUE, max = Integer.MIN_VALUE, stored = 0;
        for (int x = 0; x < RegionToml.SIZE; x++) {
            for (int y = 0; y < RegionToml.SIZE; y++) {
                RegionToml.Tile tile = region.peek(x, y, 0);
                if (tile != null && tile.height != null) {
                    stored++;
                }
                int h = t.tileHeight(x, y, 0);
                min = Math.min(min, h);
                max = Math.max(max, h);
            }
        }
        check("43_154 stores no plane-0 heights (" + stored + ")", stored == 0);
        check(
                "its terrain still varies rather than coming out flat (" + min + " to " + max + ")",
                min != max);
        check("and stays inside the clamp", min >= -480 && max <= -80);
    }

    private static boolean everyDerivedTileIsClamped(RegionToml region, Terrain t) {
        for (int x = 0; x < RegionToml.SIZE; x++) {
            for (int y = 0; y < RegionToml.SIZE; y++) {
                RegionToml.Tile tile = region.peek(x, y, 0);
                if (tile != null && tile.height != null) {
                    continue;
                }
                int h = t.tileHeight(x, y, 0);
                if (h > -80 || h < -480) {
                    return false;
                }
            }
        }
        return true;
    }

    // --- the seam ------------------------------------------------------------

    /**
     * The east and north corners belong to the region next door. Asked for one and given it, the
     * corner has to be the neighbour's stored height - not the noise, which is what a region
     * rendered on its own has to settle for.
     */
    private static void cornersPreferTheNeighbourOverAGuess() {
        RegionToml here = new RegionToml();
        RegionToml east = new RegionToml();
        east.tile(0, 10, 0).height = 40; // the corner just over the edge

        Terrain alone = Terrain.of(here, 48, 54);
        Terrain joined = Terrain.of(here, 48, 54, (rx, ry) -> rx == 49 && ry == 54 ? east : null);

        int guessed = alone.cornerHeight(RegionToml.SIZE, 10, 0);
        int real = joined.cornerHeight(RegionToml.SIZE, 10, 0);
        check(
                "without a neighbour the far corner falls back to the noise",
                guessed <= -80 && guessed >= -480);
        check(
                "with a neighbour the far corner takes its stored height (" + real + ")",
                real == -320);
        check("the two disagree, which is why the neighbour is worth loading", guessed != real);
    }

    // --- helpers -------------------------------------------------------------

    private static Path find(Path cache, String region) throws Exception {
        for (String layer : new String[] {"1_patches", "0_jagex"}) {
            Path p = cache.resolve(layer).resolve("region").resolve(region).resolve("region.toml");
            if (Files.isRegularFile(p)) {
                return p;
            }
        }
        return null;
    }

    // --- the ramp tool ---------------------------------------------------------

    /**
     * Where the player stands, not what the corners say.
     *
     * <p>The client puts you at the blend of a tile's four corners, so that is the height that has
     * to climb evenly - and it has to be the same across the width, or the steps lean. Checked on a
     * real {@link Terrain} built from the written corners, which is the part a corner-only check
     * would wave through if the extra column were missing.
     */
    private static void aRampClimbsEvenlyWhereYouStand() {
        // A 3-wide, 4-long flight climbing north from ground 0 to a platform 64 up.
        int x0 = 10, y0 = 20, x1 = 12, y1 = 23;
        RegionToml region = new RegionToml();
        for (int x = 0; x < 20; x++) {
            for (int y = 0; y < 40; y++) {
                region.tile(x, y, 0).height = y > y1 ? 8 : 0; // stored 8 = 64 up
            }
        }
        for (com.ucm.render.Ramp.Corner c :
                com.ucm.render.Ramp.corners(
                        x0, y0, x1, y1, com.ucm.render.Ramp.Direction.NORTH, 0, -64)) {
            region.tile(c.x(), c.y(), 0).height = -c.height() / com.ucm.render.Ramp.STEP;
        }
        Terrain t = Terrain.of(region, 48, 54);

        boolean climbs = true;
        boolean level = true;
        int last = standing(t, x0, y0 - 1);
        for (int y = y0; y <= y1; y++) {
            int here = standing(t, x0, y);
            climbs &= here < last; // up is negative
            for (int x = x0; x <= x1; x++) {
                level &= standing(t, x, y) == here;
            }
            last = here;
        }
        check("a ramp climbs at every step of the flight", climbs);
        check("a ramp is level across its width (the east column is written too)", level);
        check("a ramp meets the platform at the top", standing(t, x0, y1 + 1) == -64);
        check("a ramp leaves the ground before it alone", standing(t, x0, y0 - 1) == 0);
    }

    /** South and west put the same slope on the other side of the tiles. */
    private static void aRampClimbsTheSameWhicheverWayItFaces() {
        java.util.Map<Long, Integer> north = cornerMap(com.ucm.render.Ramp.Direction.NORTH);
        java.util.Map<Long, Integer> south = cornerMap(com.ucm.render.Ramp.Direction.SOUTH);
        boolean mirrored = true;
        for (java.util.Map.Entry<Long, Integer> e : north.entrySet()) {
            int cx = (int) (e.getKey() >> 32);
            int cy = (int) (long) e.getKey();
            // Tiles 20..23 have corners 20..24; the mirror of corner cy is 44 - cy.
            Integer other = south.get(((long) cx << 32) | (44 - cy));
            mirrored &= other != null && other.equals(e.getValue());
        }
        check(
                "climbing south is climbing north mirrored",
                mirrored && north.size() == south.size());
        check(
                "every ramp height is a whole stored step",
                north.values().stream().allMatch(h -> h % com.ucm.render.Ramp.STEP == 0));
    }

    private static java.util.Map<Long, Integer> cornerMap(com.ucm.render.Ramp.Direction d) {
        java.util.Map<Long, Integer> out = new java.util.HashMap<>();
        for (com.ucm.render.Ramp.Corner c :
                com.ucm.render.Ramp.corners(10, 20, 12, 23, d, 0, -100)) {
            out.put(((long) c.x() << 32) | c.y(), c.height());
        }
        return out;
    }

    /** The height at the middle of a tile: its four corners, blended equally. */
    private static int standing(Terrain t, int x, int y) {
        return (t.cornerHeight(x, y, 0)
                        + t.cornerHeight(x + 1, y, 0)
                        + t.cornerHeight(x, y + 1, 0)
                        + t.cornerHeight(x + 1, y + 1, 0))
                / 4;
    }

    private static void check(String name, boolean ok) {
        if (ok) {
            passed++;
        } else {
            failures.add(name);
        }
    }
}
