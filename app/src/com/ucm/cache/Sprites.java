package com.ucm.cache;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/**
 * Finding sprite artwork: by id, by frame, and by the name the cache knows it as.
 *
 * <p>The unpacked tree stores a sprite as a folder of numbered pngs with a {@code meta.toml} beside
 * them, and the meta's {@code name} is not a name at all - it is the cache's hash of one. So "which
 * sprite is {@code titlebox}" cannot be answered by looking; it is answered by hashing the name you
 * want and finding the meta that matches.
 *
 * <p>That means one pass over the sprite tree, which is why the answer is kept per cache rather
 * than worked out again for every lookup.
 */
public final class Sprites {

    private Sprites() {}

    /** name hash to sprite id, per toml root. */
    private static final Map<Path, Map<Integer, Integer>> BY_NAME = new HashMap<>();

    /** The sprite folders of a cache, highest priority layer first. */
    public static Path[] dirs(Path tomlRoot) {
        return tomlRoot == null ? new Path[0] : com.ucm.toml.Layers.dirs(tomlRoot, "sprite");
    }

    /**
     * One frame of a sprite, from the first layer that actually has one.
     *
     * <p>"Has one" means decodes, not exists. This cache's patch layer holds zero-byte {@code
     * 0.png} placeholders for sprites it never replaced, and treating the highest-priority
     * <em>file</em> as the answer let one of those hide perfectly good stock artwork. An override
     * that will not decode is not an override.
     */
    public static BufferedImage png(Path[] dirs, int id, int frame) {
        for (Path dir : dirs) {
            Path png = dir.resolve(String.valueOf(id)).resolve(frame + ".png");
            if (!Files.isRegularFile(png)) {
                continue;
            }
            try {
                BufferedImage img = javax.imageio.ImageIO.read(png.toFile());
                if (img != null) {
                    return img;
                }
            } catch (IOException e) {
                // Next layer down.
            }
        }
        return null;
    }

    /** Which layer a sprite's artwork actually comes from, or null. */
    public static String layerOf(Path tomlRoot, Path[] dirs, int id, int frame) {
        for (Path dir : dirs) {
            Path png = dir.resolve(String.valueOf(id)).resolve(frame + ".png");
            if (!Files.isRegularFile(png)) {
                continue;
            }
            try {
                if (javax.imageio.ImageIO.read(png.toFile()) != null) {
                    Path layer = tomlRoot == null ? null : tomlRoot.relativize(png);
                    return layer == null ? dir.toString() : layer.getName(0).toString();
                }
            } catch (IOException e) {
                // Next layer down.
            }
        }
        return null;
    }

    /**
     * Whether a patch layer really replaces a sprite rather than just repeating it.
     *
     * <p>Worth asking separately, because this cache's patch layer holds a copy of nearly every
     * sprite and most of them are byte-identical to stock. A list that called all of those
     * "patched" would be telling you almost nothing.
     */
    public static boolean overridden(Path tomlRoot, int id, int frame) {
        Path[] dirs = dirs(tomlRoot);
        byte[] first = null;
        for (Path dir : dirs) {
            Path png = dir.resolve(String.valueOf(id)).resolve(frame + ".png");
            if (!Files.isRegularFile(png)) {
                continue;
            }
            try {
                byte[] bytes = Files.readAllBytes(png);
                if (bytes.length == 0) {
                    continue; // a placeholder, not an override
                }
                if (first == null) {
                    first = bytes;
                } else {
                    return !java.util.Arrays.equals(first, bytes);
                }
            } catch (IOException e) {
                return false;
            }
        }
        return false;
    }

    /** The id the cache stores under a name, or -1 when it has none. */
    public static int idOf(Path tomlRoot, String name) {
        Integer id = byName(tomlRoot).get(Container.hash(name));
        return id == null ? -1 : id;
    }

    /**
     * Every sprite name hash in a cache, to the id carrying it.
     *
     * <p>Read once per root and kept. The scan is a few thousand small files and the answers do not
     * change while the app is open on one cache.
     */
    public static synchronized Map<Integer, Integer> byName(Path tomlRoot) {
        if (tomlRoot == null) {
            return Map.of();
        }
        Map<Integer, Integer> cached = BY_NAME.get(tomlRoot);
        if (cached != null) {
            return cached;
        }
        Map<Integer, Integer> out = new HashMap<>();
        for (Path dir : dirs(tomlRoot)) {
            if (!Files.isDirectory(dir)) {
                continue;
            }
            try (java.util.stream.Stream<Path> entries = Files.list(dir)) {
                for (Path folder : (Iterable<Path>) entries::iterator) {
                    String leaf = folder.getFileName().toString();
                    if (!leaf.chars().allMatch(Character::isDigit)) {
                        continue;
                    }
                    int id = Integer.parseInt(leaf);
                    Integer hash = nameHashIn(folder.resolve("meta.toml"));
                    // putIfAbsent, so the highest-priority layer that names a
                    // sprite is the one believed - the same order everything
                    // else in this app reads layers in.
                    if (hash != null) {
                        out.putIfAbsent(hash, id);
                    }
                }
            } catch (IOException e) {
                // A layer that will not list costs its names, not the scan.
            }
        }
        BY_NAME.put(tomlRoot, out);
        return out;
    }

    /** Forgets the cached scan, for when the sprite tree has been written to. */
    public static synchronized void forget() {
        BY_NAME.clear();
    }

    /** The {@code name = <hash>} line of a sprite meta, or null. */
    private static Integer nameHashIn(Path meta) {
        if (!Files.isRegularFile(meta)) {
            return null;
        }
        try {
            for (String line : Files.readAllLines(meta, java.nio.charset.StandardCharsets.UTF_8)) {
                String text = line.trim();
                if (!text.startsWith("name")) {
                    continue;
                }
                int eq = text.indexOf('=');
                if (eq < 0) {
                    continue;
                }
                // Stored as a signed int but compared as a hash, so the sign is
                // dropped rather than the value being trusted as a number.
                return (int) Long.parseLong(text.substring(eq + 1).trim());
            }
        } catch (IOException | NumberFormatException e) {
            return null;
        }
        return null;
    }
}
