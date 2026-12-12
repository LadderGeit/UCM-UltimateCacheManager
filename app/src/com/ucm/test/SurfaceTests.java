package com.ucm.test;

import com.ucm.render.MapRender;
import com.ucm.toml.FloorColours;
import com.ucm.toml.ObjectDefs;
import com.ucm.toml.RegionToml;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

/**
 * The surface view's colours, against the flat view's.
 *
 * <p>java -cp out com.ucm.test.SurfaceTests "&lt;cache-toml-root&gt;"
 *
 * <p>Both views resolve ground colour from the same data, so any disagreement is a bug with an
 * owner rather than an open question. That matters most for mirroring: a tile shape flipped about
 * either axis still produces a riverbank that looks like a riverbank, just on the wrong side of its
 * own tile, and by eye it is nearly impossible to be sure. There are two flips in play - tiles are
 * laid out bottom-up, and the mask rows inside a tile run down the screen - and getting either one
 * wrong looks fine in isolation.
 *
 * <p>At {@link MapRender#SUB} pixels per tile the flat view draws exactly one pixel per sub-cell,
 * so the two can be compared entry for entry with no sampling or tolerance.
 */
public final class SurfaceTests {

    private static int passed = 0;
    private static final List<String> failures = new ArrayList<>();
    private static final List<String> skipped = new ArrayList<>();

    /** Two stock and one patched, so both layers and both shapes are covered. */
    private static final String[] REGIONS = {"48_54", "49_54", "51_51"};

    public static void main(String[] args) throws Exception {
        if (args.length == 0 || args[0].isBlank()) {
            System.out.println("0 passed, 0 failed");
            System.out.println("  SKIP no cache given");
            return;
        }
        Path cache = Paths.get(args[0]);
        heightIsNearerTheCameraThanGround();
        spawnFacingMatchesTheServersTable();
        for (String region : REGIONS) {
            subTileColoursMatchTheFlatView(cache, region);
        }

        System.out.println(passed + " passed, " + failures.size() + " failed");
        for (String s : skipped) {
            System.out.println("  SKIP " + s);
        }
        for (String f : failures) {
            System.out.println("  FAIL " + f);
        }
        System.exit(failures.isEmpty() ? 0 : 1);
    }

    /**
     * Anything standing on the ground must be in front of it.
     *
     * <p>The one thing a depth buffer has to get right, and the easiest to get backwards, because a
     * heightfield seen from above barely self-occludes - gentle terrain looks perfectly fine with
     * the sign inverted. It only shows when something is placed on top of the ground and vanishes
     * into it.
     */
    private static void heightIsNearerTheCameraThanGround() {
        boolean ok = true;
        String where = null;
        for (int pitch : new int[] {5, 25, 45, 55, 70, 89}) {
            com.ucm.render.Surface3D.Camera cam = new com.ucm.render.Surface3D.Camera();
            cam.pitch = pitch;
            cam.yaw = 37;
            com.ucm.render.Surface3D.Projector p =
                    com.ucm.render.Surface3D.projector(cam, 800, 600);
            // Up is +y in world space here, so the second point is the higher one.
            double onGround = p.project(100, 0, 200)[2];
            double head = p.project(100, 400, 200)[2];
            if (!(head < onGround) && where == null) {
                ok = false;
                where =
                        "pitch "
                                + pitch
                                + ": ground="
                                + Math.round(onGround)
                                + " head="
                                + Math.round(head);
            }
        }
        check(
                "something raised above the ground is nearer the camera than it"
                        + (where == null ? "" : " - " + where),
                ok);
    }

    /**
     * Spawn facing, against the table the server reads these files with.
     *
     * <p>Pinned because the obvious guess is wrong in two independent ways and both of them still
     * produce npcs facing *a* direction: zero is south, not north, and the steps run clockwise in
     * units of 2048 rather than degrees. Nothing on screen says which of the eight a model was
     * meant to face, so this is checked against numbers rather than by eye.
     */
    private static void spawnFacingMatchesTheServersTable() {
        // io.ruin.model.map.Direction, verbatim.
        Object[][] table = {
            {"S", 0}, {"SW", 256}, {"W", 512}, {"NW", 768},
            {"N", 1024}, {"NE", 1280}, {"E", 1536}, {"SE", 1792},
        };
        String wrong = null;
        for (Object[] row : table) {
            int got = com.ucm.toml.NpcSpawns.facing((String) row[0]);
            if (got != (Integer) row[1] && wrong == null) {
                wrong = row[0] + " gave " + got + ", server says " + row[1];
            }
        }
        check(
                "every compass letter matches the server's Direction table"
                        + (wrong == null ? "" : " - " + wrong),
                wrong == null);
        check(
                "lower case and stray spaces still resolve",
                com.ucm.toml.NpcSpawns.facing(" nw ") == 768);
        check(
                "a missing or unknown direction faces south, as the server does",
                com.ucm.toml.NpcSpawns.facing(null) == 0
                        && com.ucm.toml.NpcSpawns.facing("sideways") == 0);
    }

    private static void subTileColoursMatchTheFlatView(Path cache, String name) throws Exception {
        Path file = find(cache, name);
        if (file == null) {
            skipped.add("region " + name + " not found under " + cache);
            return;
        }
        RegionToml region =
                RegionToml.parse(new String(Files.readAllBytes(file), StandardCharsets.UTF_8));
        Path anyToml = cache.resolve("0_jagex/tile/underlay.toml");
        MapRender map = new MapRender(region, FloorColours.near(anyToml), ObjectDefs.near(anyToml));

        int s = MapRender.SUB;
        BufferedImage flat = map.toImage(0, s, false);
        Color[][] sub = map.groundSubColours(0);

        int bad = 0, checked = 0;
        String first = null;
        int composited = 0;
        for (int x = 0; x < RegionToml.SIZE; x++) {
            for (int y = 0; y < RegionToml.SIZE; y++) {
                // The two deliberately part company on tiles the flat view
                // composites - a bridge deck, or a floor above showing through.
                // The flat view is a map and follows the client; the surface
                // view shows the plane being edited, because compositing there
                // would mean editing plane 0 while looking at plane 1. Asked of
                // the renderer rather than restated here, so the rule has one
                // home.
                int[] planes = map.groundPlanes(x, y, 0);
                if (planes.length != 1 || planes[0] != 0) {
                    composited++;
                    continue;
                }
                // And on tiles that declare no ground at all. The blend reaches
                // five tiles past one that does, so the surface view has a
                // colour for these; the flat view follows the client and leaves
                // them empty, which is what draws the black edge around a
                // region's mapped area.
                RegionToml.Tile t = region.peek(x, y, 0);
                if (t == null || (t.attrUnderlay == null && t.overlay == null)) {
                    composited++;
                    continue;
                }
                for (int sx = 0; sx < s; sx++) {
                    for (int sy = 0; sy < s; sy++) {
                        Color mine = sub[x * s + sx][y * s + sy];
                        if (mine == null) {
                            continue;
                        }
                        // Tiles bottom-up, and inside a tile the mask rows run
                        // down the screen - which is southward. Both flips.
                        int py = (RegionToml.SIZE - 1 - y) * s + (s - 1 - sy);
                        int theirs = flat.getRGB(x * s + sx, py) & 0xFFFFFF;
                        checked++;
                        if ((mine.getRGB() & 0xFFFFFF) != theirs && first == null) {
                            first =
                                    "tile("
                                            + x
                                            + ","
                                            + y
                                            + ") sub("
                                            + sx
                                            + ","
                                            + sy
                                            + ") surface="
                                            + Integer.toHexString(mine.getRGB() & 0xFFFFFF)
                                            + " flat="
                                            + Integer.toHexString(theirs);
                        }
                        if ((mine.getRGB() & 0xFFFFFF) != theirs) {
                            bad++;
                        }
                    }
                }
            }
        }
        check(
                name
                        + ": all "
                        + checked
                        + " sub-cells agree with the flat view"
                        + " ("
                        + composited
                        + " tiles the map composites left out)"
                        + (first == null ? "" : " - " + bad + " differ, first " + first),
                bad == 0);
    }

    private static Path find(Path cache, String region) {
        for (String layer : new String[] {"1_patches", "0_jagex"}) {
            Path p = cache.resolve(layer).resolve("region").resolve(region).resolve("region.toml");
            if (Files.isRegularFile(p)) {
                return p;
            }
        }
        return null;
    }

    private static void check(String name, boolean ok) {
        if (ok) {
            passed++;
        } else {
            failures.add(name);
        }
    }
}
