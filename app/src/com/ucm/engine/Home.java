package com.ucm.engine;

import com.ucm.Settings;
import com.ucm.render.MapRender;
import com.ucm.render.Terrain;
import com.ucm.toml.CachePaths;
import com.ucm.toml.FloorColours;
import com.ucm.toml.Layers;
import com.ucm.toml.ObjectDefs;
import com.ucm.toml.RegionToml;

import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;

/**
 * What the shell's home screen shows about the cache: what it is called, and the map around the
 * region last opened, for when the World Editor has not left a picture of it. Nothing on that
 * screen is decoration someone drew; it is the cache.
 */
final class Home {

    /** The map's middle until a region has been opened: Lumbridge. */
    private static final int DEFAULT_REGION_X = 50, DEFAULT_REGION_Y = 50;

    /**
     * Regions across and down, both odd so that the one in question is in the middle, and pixels per
     * tile. The home screen fills most of its window with this, so it is about as large as a full
     * screen: a map does not survive being magnified.
     */
    private static final int MAP_COLUMNS = 7, MAP_ROWS = 5, MAP_CELL = 4;

    private static final int MAP_BACKGROUND = 0x0d0e10;

    private static final float JPEG_QUALITY = 0.88f;

    /** The map drawn last, and what it was drawn for: it takes a second or two. */
    private static String drawnFor;

    private static Map<String, Object> drawn;

    private Home() {}

    private static Path root() {
        File cache = Settings.cache();
        return cache == null ? null : CachePaths.from(cache.toPath()).tomlRoot();
    }

    // --- the cache -----------------------------------------------------------------

    static Map<String, Object> summary() {
        Map<String, Object> out = new LinkedHashMap<>();
        Path root = root();
        out.put("resolved", root != null);
        if (root == null) {
            return out;
        }
        out.put("server", serverName(root));
        out.put("layers", Layers.under(root).size());
        return out;
    }

    /**
     * The server's folder name: the one that holds data/cache/toml, when it is laid out that way.
     */
    private static String serverName(Path root) {
        // UCM's view of a packed cache lives in its own app data, which names nothing: the folder
        // chosen does.
        if (com.ucm.Settings.packedCache() != null
                && root.toAbsolutePath()
                        .normalize()
                        .startsWith(
                                com.ucm.packed.PackedView.tomlRoot()
                                        .toAbsolutePath()
                                        .normalize())) {
            return com.ucm.Settings.packedCache().getName();
        }
        Path up = root;
        for (String expected : new String[] {"toml", "cache", "data"}) {
            if (up == null
                    || up.getFileName() == null
                    || !up.getFileName().toString().equalsIgnoreCase(expected)) {
                return root.getFileName() == null ? root.toString() : root.getFileName().toString();
            }
            up = up.getParent();
        }
        return up == null || up.getFileName() == null
                ? root.toString()
                : up.getFileName().toString();
    }

    // --- the map ----------------------------------------------------------------------

    /**
     * {@code world}: the map, or nothing when there is none to draw. One that could not be drawn is
     * tried again when asked for again, because a packed cache still being read has no regions yet.
     */
    static synchronized Map<String, Object> art() {
        Path root = root();
        if (root == null) {
            return Map.of();
        }
        String last = com.ucm.Prefs.editor(World.EDITOR_ID).get(World.LAST_REGION, null);
        long saved = last == null ? 0 : new File(last).lastModified();
        String wanted = root + "|" + last + "|" + saved;
        if (!wanted.equals(drawnFor)) {
            drawn = null;
            try {
                drawn = map(root, last);
            } catch (Exception | LinkageError ex) {
                System.err.println("[home] map: " + ex);
            }
            drawnFor = drawn == null ? null : wanted;
        }
        return drawn == null ? Map.of() : Map.of("world", drawn);
    }

    /**
     * The map around the region last opened in the World Editor - or around Lumbridge, for someone
     * who has not opened one - drawn the way the World Editor's Map view draws it. {@code opened}
     * says which of the two it is.
     */
    private static Map<String, Object> map(Path root, String last) throws Exception {
        int cx = DEFAULT_REGION_X;
        int cy = DEFAULT_REGION_Y;
        boolean opened = false;
        if (last != null) {
            Path folder = Path.of(last).getParent();
            String name = folder == null ? "" : folder.getFileName().toString();
            if (name.matches("\\d+_\\d+")) {
                String[] xy = name.split("_");
                cx = Integer.parseInt(xy[0]);
                cy = Integer.parseInt(xy[1]);
                opened = true;
            }
        }
        int cols = MAP_COLUMNS;
        int rows = MAP_ROWS;
        int x0 = cx - cols / 2;
        int y0 = cy - rows / 2;
        int cell = MAP_CELL;
        int side = RegionToml.SIZE * cell;

        List<String> layers = Layers.byPriority(root);
        Map<Long, RegionToml> loaded = new HashMap<>();
        for (int dx = 0; dx < cols; dx++) {
            for (int dy = 0; dy < rows; dy++) {
                RegionToml r = region(root, layers, x0 + dx, y0 + dy);
                if (r != null) {
                    loaded.put(key(x0 + dx, y0 + dy), r);
                }
            }
        }
        if (loaded.isEmpty()) {
            return null;
        }
        FloorColours floors = FloorColours.near(root);
        ObjectDefs defs = ObjectDefs.near(root);
        Terrain.Neighbours around = (rx, ry) -> loaded.get(key(rx, ry));

        BufferedImage out = new BufferedImage(cols * side, rows * side, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        g.setColor(new java.awt.Color(MAP_BACKGROUND));
        g.fillRect(0, 0, out.getWidth(), out.getHeight());
        for (Map.Entry<Long, RegionToml> e : loaded.entrySet()) {
            int rx = (int) (e.getKey() >> Integer.SIZE);
            int ry = e.getKey().intValue();
            BufferedImage one =
                    new MapRender(e.getValue(), floors, defs, rx, ry, around)
                            .toImage(0, cell, defs != null);
            // North up: the higher region row is drawn first.
            g.drawImage(one, (rx - x0) * side, (rows - 1 - (ry - y0)) * side, null);
        }
        g.dispose();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("image", jpeg(out));
        m.put("centre", cx + "_" + cy);
        m.put("opened", opened);
        return m;
    }

    private static long key(int x, int y) {
        return ((long) x << Integer.SIZE) | Integer.toUnsignedLong(y);
    }

    /** A region as the game would load it: from the highest layer that has it. */
    private static RegionToml region(Path root, List<String> layers, int x, int y)
            throws Exception {
        for (String layer : layers) {
            Path file =
                    root.resolve(layer)
                            .resolve("region")
                            .resolve(x + "_" + y)
                            .resolve("region.toml");
            if (Files.isRegularFile(file)) {
                return RegionToml.parse(Files.readString(file, StandardCharsets.UTF_8));
            }
        }
        return null;
    }

    // --- encoding ---------------------------------------------------------------------

    /**
     * JPEG for the large pictures: a map is mostly texture, and PNG makes it five times the size.
     */
    private static String jpeg(BufferedImage img) throws Exception {
        BufferedImage rgb = img;
        if (img.getType() != BufferedImage.TYPE_INT_RGB) {
            rgb = new BufferedImage(img.getWidth(), img.getHeight(), BufferedImage.TYPE_INT_RGB);
            Graphics2D g = rgb.createGraphics();
            g.drawImage(img, 0, 0, null);
            g.dispose();
        }
        ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
        ImageWriteParam param = writer.getDefaultWriteParam();
        param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
        param.setCompressionQuality(JPEG_QUALITY);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (var out = ImageIO.createImageOutputStream(bytes)) {
            writer.setOutput(out);
            writer.write(null, new IIOImage(rgb, null, null), param);
        } finally {
            writer.dispose();
        }
        return "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(bytes.toByteArray());
    }
}
