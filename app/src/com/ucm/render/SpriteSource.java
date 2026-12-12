package com.ucm.render;

import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.imageio.ImageIO;

/**
 * Where sprite artwork comes from, ported from {@code js/sprites.js}.
 *
 * <p>Two sources, in priority order: a server's own loose sprites ({@link #addLooseFolder}), then a
 * cache sprite tree - either the toml root (with {@code 0_jagex/} and {@code 1_patches/} inside) or
 * a single sprite folder. {@code 1_patches} wins over {@code 0_jagex} for the same id, exactly like
 * the packer.
 *
 * <p>Nothing is bundled: the artwork is Jagex's, so it comes from the cache the user points the app
 * at and is never shipped with it.
 *
 * <p>Unlike the browser, loading here is synchronous — there is no image decode race to schedule
 * around, so {@code probeSprite}/{@code scheduleRender} have no equivalent. Results (including
 * misses) are cached.
 */
public final class SpriteSource {

    /** id -> the directory holding 0.png, when a cache folder is indexed. */
    private final Map<Integer, File> cacheDirs = new HashMap<>();

    /** Decoded sprites, including nulls for known misses. */
    private final Map<Integer, BufferedImage> cache = new HashMap<>();

    private String cacheFolderName = "";

    public String cacheFolderName() {
        return cacheFolderName;
    }

    public boolean hasCacheFolder() {
        return !cacheDirs.isEmpty();
    }

    public int indexedCount() {
        return cacheDirs.size();
    }

    /**
     * Indexes a cache sprite tree. Accepts the toml root or a plain sprite folder. Returns how many
     * numbered sprite folders were found.
     */
    public int indexCacheFolder(File handle) {
        cacheDirs.clear();
        cache.clear();
        if (handle == null || !handle.isDirectory()) return 0;

        java.util.List<File> roots = new java.util.ArrayList<>();
        // Patches last so they overwrite the vanilla entry for the same id.
        for (String layer : com.ucm.toml.Layers.under(handle)) {
            File sprite = new File(new File(handle, layer), "sprite");
            if (sprite.isDirectory()) roots.add(sprite);
        }
        if (roots.isEmpty()) roots.add(handle);

        for (File root : roots) {
            File[] entries = root.listFiles();
            if (entries == null) continue;
            for (File e : entries) {
                if (!e.isDirectory()) continue;
                if (!e.getName().matches("\\d+")) continue;
                cacheDirs.put(Integer.parseInt(e.getName()), e);
            }
        }
        cacheFolderName = cacheDirs.isEmpty() ? "" : handle.getName();
        return cacheDirs.size();
    }

    /**
     * Loose sprites by id, one frame each: a server's customs/interfaces/sprites, "<id>
     * <name>.png".
     */
    private final java.util.Map<Integer, File> loose = new java.util.HashMap<>();

    /**
     * Adds a folder of loose sprites named by id ("40101 drop-viewer background.png"), which win
     * over the cache's: they are what the server packs at its next start.
     */
    public void addLooseFolder(File dir) {
        loose.clear();
        cache.clear();
        File[] files =
                dir == null ? null : dir.listFiles((d, n) -> n.toLowerCase().endsWith(".png"));
        if (files == null) return;
        for (File f : files) {
            java.util.regex.Matcher m =
                    java.util.regex.Pattern.compile("^(\\d+)[ .]").matcher(f.getName());
            if (m.find()) loose.put(Integer.parseInt(m.group(1)), f);
        }
    }

    /** Every sprite id we can show. */
    public TreeSet<Integer> allIds() {
        TreeSet<Integer> ids = new TreeSet<>(cacheDirs.keySet());
        ids.addAll(loose.keySet());
        return ids;
    }

    /** The sprite, or null when there is no artwork for that id. */
    public BufferedImage get(int id) {
        if (cache.containsKey(id)) return cache.get(id);
        BufferedImage img = load(id);
        cache.put(id, img);
        return img;
    }

    public boolean has(int id) {
        return get(id) != null;
    }

    private BufferedImage load(int id) {
        File own = loose.get(id);
        if (own != null) {
            BufferedImage img = readPng(own);
            if (img != null) return img;
        }
        File dir = cacheDirs.get(id);
        if (dir != null) {
            BufferedImage img = readPng(new File(dir, "0.png"));
            if (img != null) {
                Meta meta = readMeta(new File(dir, "meta.toml"));
                return meta == null ? img : composite(img, meta);
            }
        }
        return null;
    }

    private static BufferedImage readPng(File f) {
        if (f == null || !f.isFile()) return null;
        try {
            return ImageIO.read(f);
        } catch (IOException e) {
            return null;
        }
    }

    // --- meta.toml ---------------------------------------------------------

    /**
     * meta.toml carries the sprite's real canvas and where the art sits on it:
     *
     * <pre>
     *   size = [33, 36]
     *   sprites = [[0, [4, 6]]]      frame 0 drawn at x=4, y=6
     * </pre>
     *
     * 0.png holds only the art, so it has to be composited onto that canvas — otherwise a 24x24
     * icon stands in for a 33x36 sprite, at the wrong offset.
     */
    static final class Meta {
        final int w, h, x, y;

        Meta(int w, int h, int x, int y) {
            this.w = w;
            this.h = h;
            this.x = x;
            this.y = y;
        }
    }

    private static final Pattern SIZE_RE =
            Pattern.compile("size = \\[\\s*(\\d+)\\s*,\\s*(\\d+)\\s*\\]");
    private static final Pattern OFF_RE =
            Pattern.compile(
                    "sprites = \\[\\s*\\[\\s*\\d+\\s*,\\s*\\[\\s*(\\d+)\\s*,\\s*(\\d+)\\s*\\]");

    static Meta parseMeta(String text) {
        Matcher size = SIZE_RE.matcher(text);
        if (!size.find()) return null;
        Matcher off = OFF_RE.matcher(text);
        int x = 0, y = 0;
        if (off.find()) {
            x = Integer.parseInt(off.group(1));
            y = Integer.parseInt(off.group(2));
        }
        return new Meta(Integer.parseInt(size.group(1)), Integer.parseInt(size.group(2)), x, y);
    }

    private static Meta readMeta(File f) {
        if (f == null || !f.isFile()) return null;
        try {
            return parseMeta(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
        } catch (IOException | RuntimeException e) {
            return null; // no meta: treat the png as the whole sprite
        }
    }

    static BufferedImage composite(BufferedImage art, Meta meta) {
        if (art.getWidth() == meta.w && art.getHeight() == meta.h && meta.x == 0 && meta.y == 0) {
            return art; // already the full canvas
        }
        BufferedImage out =
                new BufferedImage(
                        Math.max(1, meta.w), Math.max(1, meta.h), BufferedImage.TYPE_INT_ARGB);
        java.awt.Graphics2D g = out.createGraphics();
        g.drawImage(art, meta.x, meta.y, null);
        g.dispose();
        return out;
    }
}
