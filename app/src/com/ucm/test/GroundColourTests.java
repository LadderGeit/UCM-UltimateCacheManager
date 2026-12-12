package com.ucm.test;

import com.ucm.render.JagexHsl;
import com.ucm.toml.ObjectDefs;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Terrain colour and object clipping - the two rules that decide whether the map view agrees with
 * the game.
 *
 * <p>Both fail quietly. A blend in the wrong colour space still produces a plausible-looking map,
 * just not the one the player sees; and an object whose clip flag is ignored draws a wall across
 * ground that is walked over daily, which sends someone hunting a collision bug that does not
 * exist.
 *
 * <p>Run: java -cp out com.ucm.test.GroundColourTests [&lt;cache toml root&gt;]
 */
public final class GroundColourTests {

    private static int passed = 0;
    private static final List<String> failures = new ArrayList<>();

    public static void main(String[] args) {
        hsl();
        clipping(args.length > 0 ? Path.of(args[0]) : null);
        roadsDoNotClip(args.length > 0 ? Path.of(args[0]) : null);

        System.out.println();
        System.out.println(passed + " passed, " + failures.size() + " failed");
        for (String f : failures) System.out.println("  FAIL  " + f);
        System.exit(failures.isEmpty() ? 0 : 1);
    }

    // --- colour space ---------------------------------------------------

    private static void hsl() {
        // A colour that survives a round trip is proof the two halves agree on
        // the packing. The earlier bug here was using the 6/3/7 short instead
        // of the 8/8/8 full form: same three fields, different scales, and the
        // whole region rendered teal.
        int[] samples = {0x3F6B2B, 0x6E5B3A, 0x9E7B4F, 0x2E4A7A, 0x1A1A1A};
        for (int rgb : samples) {
            int[] hsl = JagexHsl.fromRgb(rgb);
            int back = JagexHsl.toRgb(hsl[0] * 256 / hsl[3], hsl[1], hsl[2]);
            check("round trip " + hex(rgb) + " -> " + hex(back), near(rgb, back, 6));
        }

        // Saturated colours lose precision by construction: hue is stored
        // scaled by the multiplier and truncated on the way in and out again.
        // Underlay 115 is a saturated purple, so this loss is real terrain, not
        // a synthetic case - it just is not a defect to chase.
        int[] purple = JagexHsl.fromRgb(0x8A2BE2);
        int backPurple = JagexHsl.toRgb(purple[0] * 256 / purple[3], purple[1], purple[2]);
        check("saturated hue round trips within format precision", near(0x8A2BE2, backPurple, 12));

        check("black round trips", JagexHsl.toRgb(0, 0, 0) == 0);
        int[] white = JagexHsl.fromRgb(0xFFFFFF);
        check(
                "white round trips",
                near(0xFFFFFF, JagexHsl.toRgb(white[0] * 256 / white[3], white[1], white[2]), 2));

        // Grey carries no hue, so its multiplier must floor at 1 rather than
        // zero - a zero would divide by zero in the weighted average.
        for (int grey : new int[] {0x000000, 0x808080, 0xFFFFFF}) {
            check("multiplier floors at 1 for " + hex(grey), JagexHsl.fromRgb(grey)[3] >= 1);
        }

        // The point of weighting: a near-grey neighbour must not drag a
        // saturated tile's hue the way an unweighted average would.
        int grass = 0x3F6B2B;
        int nearGrey = 0x6A6A68;
        int[] g = JagexHsl.fromRgb(grass);
        int[] n = JagexHsl.fromRgb(nearGrey);
        int weighted = (g[0] + n[0]) * 256 / (g[3] + n[3]);
        int unweighted = (g[0] * 256 / g[3] + n[0] * 256 / n[3]) / 2;
        check(
                "grey pulls hue less when weighted",
                Math.abs(weighted - g[0] * 256 / g[3]) < Math.abs(unweighted - g[0] * 256 / g[3]));
    }

    /**
     * The road pieces in this cache are walked over, not around.
     *
     * <p>Pinned against the real definitions rather than a made-up one, because the consequence is
     * not cosmetic. The map editor carries an object's blocked tiles with it when it moves, and it
     * decides whether to by asking this predicate. Answer "blocks" for a road and editing a path
     * lays collision along it a tile at a time, which is how it was found - every road that got
     * touched came out blocked.
     *
     * <p>So these ids are here to fail loudly if the rule moves. They are the paving at home:
     * ground decorations, clip 0, no collision of their own.
     */
    private static void roadsDoNotClip(Path tomlRoot) {
        if (tomlRoot == null) {
            System.out.println("  (no cache path given - skipped the road check)");
            return;
        }
        ObjectDefs defs = ObjectDefs.near(tomlRoot);
        if (defs == null) {
            check("object definitions load for the road check", false);
            return;
        }
        int[] roads = {13705, 13709, 13710, 13711, 13713};
        for (int id : roads) {
            ObjectDefs.Def def = defs.get(id);
            check("road " + id + " is clip 0", def.clip == 0);
            check("road " + id + " does not block as ground decoration", !def.blocks(22));
        }
        // The other half of the rule: something that does clip must still say
        // so, or the check above would pass by making everything walkable.
        ObjectDefs.Def solid = new ObjectDefs.Def();
        check("a default object still blocks", solid.blocks(10));
    }

    // --- clipping -------------------------------------------------------

    private static void clipping(Path tomlRoot) {
        ObjectDefs.Def solid = new ObjectDefs.Def();
        check("absent clip means blocking (default 2)", solid.clip == 2);
        check("default wall blocks", solid.blocks(0));
        check("default scenery blocks", solid.blocks(10));
        check("wall decoration never blocks", !solid.blocks(4));
        check("ground decoration does not block at clip 2", !solid.blocks(22));

        ObjectDefs.Def open = new ObjectDefs.Def();
        open.clip = 0;
        check("clip 0 wall does not block", !open.blocks(0));
        check("clip 0 scenery does not block", !open.blocks(10));
        check("clip 0 diagonal wall does not block", !open.blocks(9));

        ObjectDefs.Def deco = new ObjectDefs.Def();
        deco.clip = 1;
        check("ground decoration blocks only at clip 1", deco.blocks(22));

        if (tomlRoot == null) {
            System.out.println("  (no cache path given - skipped the real-cache checks)");
            return;
        }
        ObjectDefs defs = ObjectDefs.near(tomlRoot.resolve("x"));
        // 10029 carries clip = 0 in this cache; 1276 is a tree and carries none.
        check("10029 reads clip 0 from cache", defs.get(10029).clip == 0);
        check("1276 (tree) blocks", defs.get(1276).blocks(10));
    }

    // --- helpers --------------------------------------------------------

    private static boolean near(int a, int b, int tolerance) {
        return Math.abs((a >> 16 & 255) - (b >> 16 & 255)) <= tolerance
                && Math.abs((a >> 8 & 255) - (b >> 8 & 255)) <= tolerance
                && Math.abs((a & 255) - (b & 255)) <= tolerance;
    }

    private static String hex(int rgb) {
        return String.format("%06X", rgb);
    }

    private static void check(String what, boolean ok) {
        if (ok) passed++;
        else failures.add(what);
    }
}
