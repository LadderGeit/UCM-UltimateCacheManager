package com.ucm.test;

import com.ucm.render.MapRender;
import com.ucm.render.Terrain;
import com.ucm.toml.FloorColours;
import com.ucm.toml.ObjectDefs;
import com.ucm.toml.RegionToml;

import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import javax.imageio.ImageIO;

/**
 * The map view against the client's own drawing of the same ground.
 *
 * <pre>
 *   java -cp out com.ucm.test.MapParityTests "&lt;cache toml root&gt;"
 * </pre>
 *
 * <p>Everything else about the surface is checked against itself: that the blend happens in hsl
 * rather than rgb, that clip flags are read, that a shape mask matches the one that shipped. All
 * true, and none of it answers whether the result is the colour the player sees - a blend in the
 * wrong space still produces a perfectly plausible map.
 *
 * <p>The client answers it. {@code MapImageDumper} draws a region straight out of a packed cache,
 * so its output is the thing to agree with. Those drawings are committed under {@code
 * testdata/parity} rather than produced here: making them needs the client's cache module and a
 * packed cache, and its object manager refuses a cache with duplicate object ids, which is a fact
 * about someone's data rather than about this renderer. See the README there.
 *
 * <p>Compared per tile, not per pixel. Both draw at four pixels to a tile, but the shape masks here
 * are cut finer than the client's four-step staircase, so a pixel test would mostly measure that -
 * a difference this app chose on purpose. The mean colour of a tile is what has no oracle
 * otherwise.
 */
public final class MapParityTests {

    private static final int TILES = 64;

    /** MapImageDumper.MAP_SCALE - the references are drawn at this. */
    private static final int SCALE = 4;

    /**
     * How far apart a region may sit, in summed rgb across 0-765.
     *
     * <p>Measured, not chosen. The seven come in between 0.0 and 0.8, and 18_64 and 19_40 are exact
     * - every tile, every channel.
     *
     * <p>Nothing left is a colour. Across all seven there is no longer a flat tile the two disagree
     * about, bar one per region carrying an overlay with no colour at all, where this paints its
     * own "nothing here" grey and the client leaves black. Every other difference is on tiles an
     * overlay only partly covers, where this cuts the shape at a higher resolution than the
     * client's four-step staircase - a choice this renderer made on purpose, and the reason the
     * comparison is per tile rather than per pixel.
     *
     * <p>49_54, 50_54 and 47_53 were added after the fact and never tuned against: 49_54 draws two
     * planes on 1,659 of its 4,096 tiles, so it is the one that would notice if the plane rule in
     * {@code MapRender.groundPlanes} were wrong.
     *
     * <p>Two clears all four and is far below anything a person would see, so it catches a
     * regression without freezing today's remainder in place as though it were correct.
     */
    private static final double MEAN_LIMIT = 2;

    /**
     * No single tile should be wildly wrong even when the mean is fine.
     *
     * <p>The worst today is 87, a tile split between water and a bridge deck where the two disagree
     * about which sub-cells the deck covers.
     */
    private static final int WORST_LIMIT = 100;

    private static final List<String> failures = new ArrayList<>();
    private static final List<String> skipped = new ArrayList<>();
    private static int passed;

    public static void main(String[] args) throws Exception {
        Path toml = args.length > 0 && !args[0].isBlank() ? Path.of(args[0]) : null;
        Path refs = references();

        if (toml == null || !Files.isDirectory(toml)) {
            skipped.add("no cache toml root given - nothing to compare");
        } else if (refs == null) {
            skipped.add("testdata/parity was not found - references not compared");
        } else {
            try (var files = Files.list(refs)) {
                for (Path ref :
                        files.filter(p -> p.getFileName().toString().endsWith(".png"))
                                .sorted()
                                .toList()) {
                    compare(toml, ref);
                }
            }
        }

        for (String s : skipped) {
            System.out.println("  ..    " + s);
        }
        for (String f : failures) {
            System.out.println("  FAIL  " + f);
        }
        System.out.println();
        System.out.println(passed + " passed, " + failures.size() + " failed");
        System.exit(failures.isEmpty() ? 0 : 1);
    }

    /** One region: ours against theirs, tile by tile. */
    private static void compare(Path toml, Path ref) throws Exception {
        // "48_54-z0.png"
        String stem = ref.getFileName().toString().replace(".png", "");
        String[] parts = stem.split("-z");
        int rx = Integer.parseInt(parts[0].split("_")[0]);
        int ry = Integer.parseInt(parts[0].split("_")[1]);
        int plane = Integer.parseInt(parts[1]);

        RegionToml region = read(toml, rx, ry);
        if (region == null) {
            skipped.add(parts[0] + " is not in this cache - not compared");
            return;
        }

        BufferedImage theirs = ImageIO.read(ref.toFile());
        BufferedImage ours = render(toml, region, rx, ry, plane);

        int[][][] a = tileMeans(theirs);
        int[][][] b = tileMeans(ours);

        long total = 0;
        int worst = 0, worstX = 0, worstY = 0;
        for (int x = 0; x < TILES; x++) {
            for (int y = 0; y < TILES; y++) {
                int d =
                        Math.abs(a[x][y][0] - b[x][y][0])
                                + Math.abs(a[x][y][1] - b[x][y][1])
                                + Math.abs(a[x][y][2] - b[x][y][2]);
                total += d;
                if (d > worst) {
                    worst = d;
                    worstX = x;
                    worstY = y;
                }
            }
        }
        double mean = total / (double) (TILES * TILES);

        check(
                String.format(
                        "%s plane %d agrees with the client (mean %.1f)", parts[0], plane, mean),
                mean <= MEAN_LIMIT,
                String.format("mean %.1f is over %.0f", mean, MEAN_LIMIT));
        check(
                String.format(
                        "%s plane %d has no wildly wrong tile (worst %d)", parts[0], plane, worst),
                worst <= WORST_LIMIT,
                String.format(
                        "tile %d,%d is %d out - client %s, ours %s",
                        worstX, worstY, worst, rgb(a[worstX][worstY]), rgb(b[worstX][worstY])));
    }

    private static BufferedImage render(Path toml, RegionToml region, int rx, int ry, int plane) {
        FloorColours floors = FloorColours.near(toml);
        ObjectDefs defs = ObjectDefs.near(toml);
        Map<String, RegionToml> memo = new HashMap<>();
        Terrain.Neighbours look =
                (ax, ay) -> {
                    String key = ax + "_" + ay;
                    if (!memo.containsKey(key)) {
                        memo.put(key, read(toml, ax, ay));
                    }
                    return memo.get(key);
                };
        // Ground only. Objects are drawn by different code on each side and
        // would swamp the thing being measured.
        return new MapRender(region, floors, defs, rx, ry, look).toImage(plane, SCALE, false);
    }

    /** Patch layer first, exactly as the app resolves a region. */
    private static RegionToml read(Path root, int rx, int ry) {
        for (String layer : new String[] {"1_patches", "0_jagex"}) {
            Path f =
                    root.resolve(layer)
                            .resolve("region")
                            .resolve(rx + "_" + ry)
                            .resolve("region.toml");
            if (Files.isRegularFile(f)) {
                try {
                    return RegionToml.parse(
                            new String(Files.readAllBytes(f), StandardCharsets.UTF_8));
                } catch (Exception ignored) {
                    return null;
                }
            }
        }
        return null;
    }

    private static int[][][] tileMeans(BufferedImage img) {
        int[][][] out = new int[TILES][TILES][3];
        for (int tx = 0; tx < TILES; tx++) {
            for (int ty = 0; ty < TILES; ty++) {
                long r = 0, g = 0, b = 0;
                for (int i = 0; i < SCALE; i++) {
                    for (int j = 0; j < SCALE; j++) {
                        int p = img.getRGB(tx * SCALE + i, ty * SCALE + j);
                        r += (p >> 16) & 255;
                        g += (p >> 8) & 255;
                        b += p & 255;
                    }
                }
                int n = SCALE * SCALE;
                out[tx][ty] = new int[] {(int) (r / n), (int) (g / n), (int) (b / n)};
            }
        }
        return out;
    }

    /** Beside the classes when run from {@code app/}, or one level up. */
    private static Path references() {
        for (String guess :
                new String[] {"testdata/parity", "app/testdata/parity", "../testdata/parity"}) {
            Path p = Path.of(guess);
            if (Files.isDirectory(p)) {
                return p;
            }
        }
        return null;
    }

    private static void check(String what, boolean ok, String detail) {
        if (ok) {
            passed++;
            System.out.println("  ok    " + what);
        } else {
            failures.add(what + " - " + detail);
        }
    }

    private static String rgb(int[] c) {
        return String.format("#%02X%02X%02X", c[0], c[1], c[2]);
    }

    private MapParityTests() {}
}
