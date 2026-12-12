import com.ucm.cache.MapFormat;
import com.ucm.render.MapRender;
import com.ucm.render.Rgb;
import com.ucm.render.Terrain;
import com.ucm.toml.CachePaths;
import com.ucm.toml.FloorColours;
import com.ucm.toml.Layers;
import com.ucm.toml.ObjectDefs;
import com.ucm.toml.RegionToml;

import net.runelite.cache.MapImageDumper;
import net.runelite.cache.fs.Store;
import net.runelite.cache.region.Region;
import net.runelite.cache.region.RegionLoader;
import net.runelite.cache.util.KeyProvider;
import net.runelite.cache.util.XteaKeyManager;

import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import javax.imageio.ImageIO;

/**
 * UCM's ground against the client's own, tile for tile.
 *
 * <p>The map view has had no external reference: its tests check that the blend happens in HSL
 * rather than rgb and that clip flags are read, which is a different question from whether the
 * result is the colour the player sees. The client ships a renderer for exactly this - {@code
 * MapImageDumper} draws a region straight out of the packed cache - so it can answer that question
 * directly instead of by eye.
 *
 * <p>Compared per tile rather than per pixel. Both draw at four pixels to a tile, but UCM's shape
 * masks are cut at a higher resolution than the client's four-step staircase, so a pixel test would
 * mostly measure that difference. The mean colour of each tile is the thing with no oracle today.
 *
 * <pre>
 *   java -cp ... ParityCheck &lt;tomlRoot&gt; &lt;packedCacheDir&gt; &lt;rx_ry&gt; [plane] [outDir]
 * </pre>
 */
public class ParityCheck {

    private static final int TILES = MapFormat.REGION_TILES;
    private static final int SCALE = 4; // MapImageDumper.MAP_SCALE

    /** Tiles further apart than these, in summed rgb, are counted as off and as far off. */
    private static final int OFF = 16, FAR_OFF = 48;

    /** The report lists this many paint groups, worst first. */
    private static final int GROUPS_SHOWN = 6;

    /** Samples come from the worst group with at least this many tiles. */
    private static final int FOCUS_MIN_TILES = 50;

    /** How many samples, each at least this far apart. */
    private static final int SAMPLES = 5, SAMPLE_MIN_APART = 12;

    /** The difference panel's brightness per unit apart, and the gap between the panels. */
    private static final int DIFF_GAIN = 3, PANEL_GAP = 8;

    /** The region UCM drew, kept so the report can say what each tile carries. */
    private static RegionToml LAST_REGION;

    public static void main(String[] args) throws Exception {
        Path tomlRoot = Path.of(args[0]);
        File packed = new File(args[1]);
        String name = args[2];
        int plane = args.length > 3 ? Integer.parseInt(args[3]) : 0;
        Path out = Path.of(args.length > 4 ? args[4] : ".");

        int rx = Integer.parseInt(name.split("_")[0]);
        int ry = Integer.parseInt(name.split("_")[1]);

        BufferedImage theirs = client(packed, rx, ry, plane);
        if (theirs == null) {
            System.out.println("the client has no region " + name + " to draw");
            return;
        }
        BufferedImage ours = ucm(tomlRoot, rx, ry, plane);
        RegionToml region = LAST_REGION;

        // Per-tile mean colour, both sides.
        int[][][] a = tileMeans(theirs);
        int[][][] b = tileMeans(ours);

        long total = 0;
        int worst = -1, worstX = -1, worstY = -1, over16 = 0, over48 = 0, counted = 0;
        int[][] delta = new int[TILES][TILES];
        for (int x = 0; x < TILES; x++) {
            for (int y = 0; y < TILES; y++) {
                int d =
                        Math.abs(a[x][y][0] - b[x][y][0])
                                + Math.abs(a[x][y][1] - b[x][y][1])
                                + Math.abs(a[x][y][2] - b[x][y][2]);
                delta[x][y] = d;
                total += d;
                counted++;
                if (d > OFF) over16++;
                if (d > FAR_OFF) over48++;
                if (d > worst) {
                    worst = d;
                    worstX = x;
                    worstY = y;
                }
            }
        }

        System.out.printf("region %s plane %d, %d tiles compared%n", name, plane, counted);
        System.out.printf(
                "  mean difference   %.1f  (summed rgb, 0-%d)%n",
                total / (double) counted, Rgb.CHANNELS * Rgb.CHANNEL_MAX);
        System.out.printf(
                "  more than %d out  %d  (%.1f%%)%n", OFF, over16, 100.0 * over16 / counted);
        System.out.printf(
                "  more than %d out  %d  (%.1f%%)%n", FAR_OFF, over48, 100.0 * over48 / counted);
        System.out.printf(
                "  worst tile        %d,%d  by %d   client %s   ucm %s%n",
                worstX, worstY, worst, rgb(a[worstX][worstY]), rgb(b[worstX][worstY]));

        // Signed, per channel. A systematic offset means one side shades or
        // scales the whole map differently; noise around zero means the two
        // disagree tile by tile about the colour itself.
        long sr = 0, sg = 0, sb = 0;
        for (int x = 0; x < TILES; x++) {
            for (int y = 0; y < TILES; y++) {
                sr += b[x][y][0] - a[x][y][0];
                sg += b[x][y][1] - a[x][y][1];
                sb += b[x][y][2] - a[x][y][2];
            }
        }
        System.out.printf(
                "  ucm minus client  r %+.1f  g %+.1f  b %+.1f  (mean, signed)%n",
                sr / (double) counted, sg / (double) counted, sb / (double) counted);

        // A score on its own says how far apart they are, not what is wrong.
        // Grouping the disagreement by what is actually on the tile turns it
        // into somewhere to look.
        Map<String, int[]> byPaint = new TreeMap<>();
        for (int x = 0; x < TILES; x++) {
            for (int y = 0; y < TILES; y++) {
                RegionToml.Tile t = region.peek(x, y, plane);
                String key = paintOf(t);
                int[] acc = byPaint.computeIfAbsent(key, k -> new int[2]);
                acc[0] += delta[x][y];
                acc[1]++;
            }
        }
        List<Map.Entry<String, int[]>> worstPaint = new ArrayList<>(byPaint.entrySet());
        worstPaint.sort((p1, p2) ->
                Double.compare(
                        p2.getValue()[0] / (double) p2.getValue()[1],
                        p1.getValue()[0] / (double) p1.getValue()[1]));
        System.out.println("  worst by what the tile is painted with:");
        for (int i = 0; i < Math.min(GROUPS_SHOWN, worstPaint.size()); i++) {
            Map.Entry<String, int[]> e = worstPaint.get(i);
            System.out.printf(
                    "    %-14s mean %6.1f over %d tiles%n",
                    e.getKey(), e.getValue()[0] / (double) e.getValue()[1], e.getValue()[1]);
        }

        // A few real tiles of the worst group, against the colour the cache
        // actually stores for them - which says whether one side is shading it
        // and the other is not, or whether they disagree about the colour.
        String focus = null;
        for (Map.Entry<String, int[]> e : worstPaint) {
            if (e.getValue()[1] >= FOCUS_MIN_TILES) {
                focus = e.getKey();
                break;
            }
        }
        if (focus != null) {
            System.out.println("  samples from " + focus + " (the biggest group that disagrees):");
            int shown = 0;
            for (int x = 0; x < TILES && shown < SAMPLES; x++) {
                for (int y = 0; y < TILES && shown < SAMPLES; y++) {
                    RegionToml.Tile t = region.peek(x, y, plane);
                    if (!focus.equals(paintOf(t)) || delta[x][y] < SAMPLE_MIN_APART) continue;
                    System.out.printf(
                            "    tile %2d,%2d  client %s   ucm %s   apart by %d%n",
                            x, y, rgb(a[x][y]), rgb(b[x][y]), delta[x][y]);
                    shown++;
                }
            }
        }

        Files.createDirectories(out);
        // The reference the suite will compare against: the client's own
        // drawing, committed so the tests need no client tree or packed cache.
        ImageIO.write(theirs, "png", out.resolve(name + "-z" + plane + ".png").toFile());
        ImageIO.write(ours, "png", out.resolve("parity-ucm.png").toFile());
        ImageIO.write(
                sideBySide(theirs, ours, delta),
                "png",
                out.resolve("parity-" + name + "-z" + plane + ".png").toFile());
        System.out.println(
                "  wrote parity-" + name + "-z" + plane + ".png" + " (client | ucm | difference)");
    }

    /** The client's own drawing of the region, ground only. */
    private static BufferedImage client(File cacheDir, int rx, int ry, int plane) throws Exception {
        Store store = new Store(cacheDir);
        store.load();

        KeyProvider keys = new XteaKeyManager();
        RegionLoader loader = new RegionLoader(store, keys);
        MapImageDumper dumper = new MapImageDumper(store, loader);
        // Ground only: objects, walls, icons and labels are drawn by different
        // code on both sides and would drown out the thing being measured.
        dumper.setRenderObjects(false);
        dumper.setRenderIcons(false);
        dumper.setRenderWalls(false);
        dumper.setRenderLabels(false);
        dumper.load();

        for (Region r : loader.getRegions()) {
            if (r.getRegionX() == rx && r.getRegionY() == ry) {
                return dumper.drawRegion(r, plane);
            }
        }
        return null;
    }

    /** UCM's, at the same four pixels to a tile, with the same neighbours. */
    private static BufferedImage ucm(Path tomlRoot, int rx, int ry, int plane) throws Exception {
        CachePaths paths = CachePaths.from(tomlRoot);
        FloorColours floors = FloorColours.near(tomlRoot);
        ObjectDefs defs = ObjectDefs.near(tomlRoot);

        Map<String, RegionToml> memo = new HashMap<>();
        Terrain.Neighbours look =
                (ax, ay) -> {
                    String key = ax + "_" + ay;
                    if (!memo.containsKey(key)) memo.put(key, read(tomlRoot, ax, ay));
                    return memo.get(key);
                };

        RegionToml region = read(tomlRoot, rx, ry);
        LAST_REGION = region;
        MapRender render = new MapRender(region, floors, defs, rx, ry, look);
        return render.toImage(plane, SCALE, false);
    }

    private static RegionToml read(Path root, int rx, int ry) {
        for (String layer : new String[] {Layers.DEFAULT_PATCH, Layers.STOCK}) {
            Path f =
                    root.resolve(layer)
                            .resolve("region")
                            .resolve(rx + "_" + ry)
                            .resolve("region.toml");
            if (Files.isRegularFile(f)) {
                try {
                    return RegionToml.parse(
                            new String(Files.readAllBytes(f), StandardCharsets.UTF_8));
                } catch (Exception e) {
                    return null;
                }
            }
        }
        return null;
    }

    /**
     * The mean colour of every tile.
     *
     * <p>Both images put north at the top and run y downward, so the same pixel block is the same
     * tile on each side; nothing is flipped here.
     */
    private static int[][][] tileMeans(BufferedImage img) {
        int[][][] out = new int[TILES][TILES][Rgb.CHANNELS];
        for (int tx = 0; tx < TILES; tx++) {
            for (int ty = 0; ty < TILES; ty++) {
                long r = 0, g = 0, b = 0;
                for (int i = 0; i < SCALE; i++) {
                    for (int j = 0; j < SCALE; j++) {
                        int p = img.getRGB(tx * SCALE + i, ty * SCALE + j);
                        r += Rgb.red(p);
                        g += Rgb.green(p);
                        b += Rgb.blue(p);
                    }
                }
                int n = SCALE * SCALE;
                out[tx][ty] = new int[] {(int) (r / n), (int) (g / n), (int) (b / n)};
            }
        }
        return out;
    }

    /** Client, UCM, and where they disagree - brighter is further apart. */
    private static BufferedImage sideBySide(BufferedImage a, BufferedImage b, int[][] delta) {
        int w = TILES * SCALE, gap = PANEL_GAP, panels = 3;
        BufferedImage out =
                new BufferedImage(w * panels + gap * (panels - 1), w, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < w; y++) {
            for (int x = 0; x < w; x++) {
                out.setRGB(x, y, a.getRGB(x, y));
                out.setRGB(w + gap + x, y, b.getRGB(x, y));
                int d = Math.min(Rgb.CHANNEL_MAX, delta[x / SCALE][y / SCALE] * DIFF_GAIN);
                out.setRGB((w + gap) * 2 + x, y, Rgb.of(d, d, d));
            }
        }
        return out;
    }

    /** What a tile is painted with, as the report groups tiles. */
    private static String paintOf(RegionToml.Tile t) {
        if (t == null) return "no tile";
        // attrOverlay is the shape and rotation code, not the id - keying on it
        // just buckets every unshaped tile together.
        if (t.overlay != null) return "overlay " + t.overlay;
        if (t.attrUnderlay != null) return "underlay " + (t.attrUnderlay - MapFormat.UNDERLAY_BASE);
        return "bare";
    }

    private static String rgb(int[] c) {
        return String.format("#%02X%02X%02X", c[0], c[1], c[2]);
    }
}
