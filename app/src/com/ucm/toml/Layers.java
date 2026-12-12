package com.ucm.toml;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The layer folders under a cache root, and which of them wins.
 *
 * <p>The dump's convention, and the only thing worth relying on: a folder whose name starts with
 * {@code 0_} is the stock cache, anything else is layered over it, and layers apply in name order
 * so a later name wins. {@code 0_jagex} and {@code 1_patches} are what this dumper happens to call
 * them.
 *
 * <p>Written down once because it was written down twenty-nine times, as those two literals, in
 * fifteen files. Every one of them silently assumed there were exactly two layers with exactly
 * those names - which this cache already breaks: it carries {@code 1_pets}, {@code 1_slayer},
 * {@code 1_cs2}, {@code 1_keymaster} and {@code 1_dragon_hunter_bow} as well, and {@code 1_pets}
 * alone holds 173 npcs and 176 items that a two-name list cannot see.
 *
 * <p>Nothing here is configurable, on purpose. It is a rule about the dump format rather than a
 * preference, and a setting for it would be a setting nobody could answer correctly.
 */
public final class Layers {

    /** The stock layer: the game's own definitions, as dumped. */
    public static final String STOCK = "0_jagex";

    /** What a fresh patch is called when a cache has no patch layer yet. */
    public static final String DEFAULT_PATCH = "1_patches";

    private Layers() {}

    /**
     * Drops the held listings, for right after this app creates a folder.
     *
     * <p>The timestamp check catches anything changed outside the app, but only as finely as the
     * filesystem records: NTFS is exact enough, exFAT rounds to 10ms and FAT to two seconds, and a
     * layer created inside one of those ticks would be invisible until the next one. The app knows
     * when it has made a folder, so it says so rather than relying on that.
     */
    public static void forget() {
        SEEN.clear();
    }

    /** Whether a layer is the stock dump rather than something over it. */
    public static boolean isStock(String layer) {
        return layer != null && layer.startsWith("0_");
    }

    /** One listing, and the directory timestamp that says it is still current. */
    private record Listing(long modified, List<String> names) {}

    private static final java.util.Map<String, Listing> SEEN =
            new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * Every layer folder, in application order - stock first, then patches by name. Empty when
     * there is no cache there.
     *
     * <p>Held between calls, because this is asked constantly and the answer changes about once a
     * year. Listing the root costs 0.6ms and {@code ItemCache.load} asks three times per item,
     * which on a 31,176-item cache is 57 of the 105 seconds a name index rebuild used to take -
     * directory listings, not reading the items.
     *
     * <p>Kept honest by the folder's own timestamp, which a filesystem updates when an entry is
     * added or removed, so a new layer is still picked up. One stat is a tenth of the cost of a
     * listing.
     */
    public static List<String> under(Path tomlRoot) {
        if (tomlRoot == null) {
            return List.of();
        }
        File dir = tomlRoot.toFile();
        String key = dir.getPath();
        long modified = dir.lastModified();
        Listing held = SEEN.get(key);
        if (held != null && held.modified == modified) {
            return held.names();
        }
        File[] kids = dir.listFiles(File::isDirectory);
        if (kids == null) {
            return List.of();
        }
        List<String> names = new ArrayList<>();
        for (File f : kids) {
            names.add(f.getName());
        }
        names.sort(String::compareTo);
        names = List.copyOf(names); // shared between callers, so not editable
        SEEN.put(key, new Listing(modified, names));
        return names;
    }

    /** The same, highest priority first - the order a per-key merge reads in. */
    public static List<String> byPriority(Path tomlRoot) {
        List<String> names = new ArrayList<>(under(tomlRoot));
        java.util.Collections.reverse(names);
        return names;
    }

    /** The stock layer's name, or null when the cache has none. */
    public static String stock(Path tomlRoot) {
        for (String layer : under(tomlRoot)) {
            if (isStock(layer)) {
                return layer;
            }
        }
        return null;
    }

    /** Patch layers only, highest priority first. */
    public static List<String> patches(Path tomlRoot) {
        List<String> out = new ArrayList<>();
        for (String layer : byPriority(tomlRoot)) {
            if (!isStock(layer)) {
                out.add(layer);
            }
        }
        return out;
    }

    /**
     * Where a new patch is written when nothing already defines the entry.
     *
     * <p>The general patch layer if this cache has one, and only otherwise the highest-priority
     * layer that exists.
     *
     * <p>Not simply "highest priority", which is the trap: sorted by name the top layer of this
     * cache is {@code 1_slayer}, so that rule would quietly start writing every new item and region
     * patch into a themed layer that exists to hold one feature's overrides. Priority decides what
     * is <em>read</em> first; it does not decide where an unrelated edit belongs.
     */
    public static String patchTarget(Path tomlRoot) {
        List<String> patches = patches(tomlRoot);
        if (patches.contains(DEFAULT_PATCH)) {
            return DEFAULT_PATCH;
        }
        return patches.isEmpty() ? DEFAULT_PATCH : patches.get(0);
    }

    /**
     * One kind's folder in every layer that has it, highest priority first.
     *
     * @param kind {@code item}, {@code npc}, {@code object} and so on
     */
    public static Path[] dirs(Path tomlRoot, String kind) {
        if (tomlRoot == null) {
            return new Path[0];
        }
        List<Path> out = new ArrayList<>();
        for (String layer : byPriority(tomlRoot)) {
            out.add(tomlRoot.resolve(layer).resolve(kind));
        }
        return out.toArray(new Path[0]);
    }

    /** The same, but only folders that exist - for listing rather than reading. */
    public static Path[] presentDirs(Path tomlRoot, String kind) {
        List<Path> out = new ArrayList<>();
        for (Path dir : dirs(tomlRoot, kind)) {
            if (java.nio.file.Files.isDirectory(dir)) {
                out.add(dir);
            }
        }
        return out.toArray(new Path[0]);
    }

    /** Layer names as an array, for the few callers that want one. */
    public static String[] names(Path tomlRoot) {
        return under(tomlRoot).toArray(new String[0]);
    }

    /** Highest priority first, as an array. */
    public static String[] namesByPriority(Path tomlRoot) {
        return byPriority(tomlRoot).toArray(new String[0]);
    }

    /** Convenience for the callers that hold a {@link File}. */
    public static List<String> under(File tomlRoot) {
        return under(tomlRoot == null ? null : tomlRoot.toPath());
    }

    public static String[] namesByPriority(File tomlRoot) {
        return namesByPriority(tomlRoot == null ? null : tomlRoot.toPath());
    }

    public static String patchTarget(File tomlRoot) {
        return patchTarget(tomlRoot == null ? null : tomlRoot.toPath());
    }

    /** Sorts a layer name so the stock one comes last where patches win. */
    public static int priority(String layer) {
        return isStock(layer) ? 1 : 0;
    }

    /** Every layer folder that exists under a root, as paths. */
    public static Path[] roots(Path tomlRoot) {
        List<Path> out = new ArrayList<>();
        for (String layer : byPriority(tomlRoot)) {
            out.add(tomlRoot.resolve(layer));
        }
        return out.toArray(new Path[0]);
    }

    /** Whether a path sits inside the stock layer. */
    public static boolean inStock(Path file, Path tomlRoot) {
        String stock = stock(tomlRoot);
        return stock != null
                && file != null
                && Arrays.asList(file.toString().split("[\\\\/]")).contains(stock);
    }
}
