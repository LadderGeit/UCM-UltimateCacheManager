package com.ucm;

import com.ucm.item.ItemCache;
import com.ucm.item.ItemIcon;
import com.ucm.toml.CachePaths;
import com.ucm.toml.Defs;

import java.io.File;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * One reader per cache folder, shared by everything that only reads.
 *
 * <p>Each of these holds parsed work: an {@link ItemCache} keeps decoded models and their bytes,
 * {@link Defs} keeps one definition per id, and {@link ItemIcon} keeps rendered icons. Four editors
 * each building their own meant the same 30,000-odd item tomls and every model behind them were
 * parsed up to four times over, once per tab the user happened to open.
 *
 * <p>Keyed by the folder's canonical path, so pointing an editor at a different cache gets a
 * different reader rather than a stale one, and two spellings of the same folder get the same.
 *
 * <h2>What is deliberately not here</h2>
 *
 * <p>The Item Manager keeps its own {@link ItemCache} and {@link ItemIcon}, and should. It
 * <em>writes</em> - entries are edited in memory and held dirty until Save. Sharing that cache
 * would trade a load-time saving for a class of bug where an unsaved edit silently changes what
 * another view draws.
 *
 * <p>Everything here is read-only by contract. Anything that starts writing through one of these
 * has to stop using it.
 */
public final class Caches {

    private static final Map<String, ItemCache> ITEMS = new ConcurrentHashMap<>();
    private static final Map<String, ItemIcon> ICONS = new ConcurrentHashMap<>();
    private static final Map<String, Defs> NPCS = new ConcurrentHashMap<>();
    private static final Map<String, Defs> OBJECTS = new ConcurrentHashMap<>();

    private Caches() {}

    /** Models, sprites and item entries for one cache. Null for no folder. */
    public static ItemCache items(File tomlRoot) {
        String key = key(tomlRoot);
        return key == null ? null : ITEMS.computeIfAbsent(key, k -> new ItemCache(tomlRoot));
    }

    /** Rendered item icons, over the same {@link ItemCache}. */
    public static ItemIcon icons(File tomlRoot) {
        String key = key(tomlRoot);
        if (key == null) {
            return null;
        }
        ItemCache cache = items(tomlRoot);
        return cache == null ? null : ICONS.computeIfAbsent(key, k -> new ItemIcon(cache));
    }

    public static Defs npcs(CachePaths paths) {
        Path root = paths == null ? null : paths.tomlRoot();
        String key = root == null ? null : key(root.toFile());
        return key == null ? null : NPCS.computeIfAbsent(key, k -> Defs.npcs(paths));
    }

    public static Defs objects(CachePaths paths) {
        Path root = paths == null ? null : paths.tomlRoot();
        String key = root == null ? null : key(root.toFile());
        return key == null ? null : OBJECTS.computeIfAbsent(key, k -> Defs.objects(paths));
    }

    private static final Map<String, com.ucm.item.ItemStats> STATS = new ConcurrentHashMap<>();

    /**
     * Equipment bonuses for one cache's server, read once.
     *
     * <p>Shared for the reason everything here is shared: the file is 5.2MB and takes about 270ms
     * to read, and an editor per tab would pay that per tab. Never null - a server with no such
     * file gives an empty one, and callers ask it rather than checking first.
     */
    public static com.ucm.item.ItemStats itemStats(File tomlRoot) {
        String key = key(tomlRoot);
        return key == null
                ? com.ucm.item.ItemStats.read(null)
                : STATS.computeIfAbsent(key, k -> com.ucm.item.ItemStats.read(tomlRoot));
    }

    private static final Map<String, Map<Integer, String>> NAMES = new ConcurrentHashMap<>();
    private static final Map<String, String> STAMPS = new ConcurrentHashMap<>();

    /**
     * Every name for one kind, from the cheapest source that is still current.
     *
     * <p>Three layers, which is what makes the Browser open in seconds and what anything else
     * searching by name has to use or pay for again:
     *
     * <ol>
     *   <li>read already this run, and the folder has not changed - instant;
     *   <li>read on a previous run and stored on disk - a single file;
     *   <li>neither, so every definition is read and the result stored.
     * </ol>
     *
     * <p>Layer three is the one to avoid: this cache has 31,132 item tomls and 14,790 npc ones, and
     * reading them is the difference between a dialog that opens and one that appears to hang.
     *
     * @param what a short name for the kind, used to name the stored index
     * @param dirs the folders whose contents decide whether the index is stale
     * @param readAll builds the names from scratch. Called off the event thread and only when the
     *     first two layers miss.
     */
    /**
     * The same, able to rebuild only the part of the index that moved.
     *
     * <p>The three layers above still apply. This adds a fourth between the stored index and
     * reading everything: when the only thing that has changed since the index was written is a
     * patch layer, the ids those layers touch are resolved again one at a time and the rest of the
     * stored index is kept.
     *
     * <p>That is the case that actually happens. Editing one item in the Item Manager used to cost
     * a full pass over 31,132 tomls before the next browser would open, because the stamp had moved
     * and a stamp is all or nothing. Patch layers hold 708, 176, 151, 20 and 1 files here, so the
     * work drops to roughly a thousand ids for items and twenty for objects.
     *
     * <p>A stock layer moving still reads everything, deliberately - see {@link
     * com.ucm.toml.NameIndex#onlyPatchesMoved}.
     *
     * @param resolve the name for one id, read the way {@code readAll} would read it. Empty or null
     *     removes the id from the index, which is what a deleted patch file looks like once it has
     *     fallen back to the layer underneath and found nothing there.
     */
    public static Map<Integer, String> names(
            String what,
            Path tomlRoot,
            Path[] dirs,
            java.util.function.Supplier<Map<Integer, String>> readAll,
            java.util.function.IntFunction<String> resolve) {
        if (tomlRoot == null) {
            return Map.of();
        }
        String key = what + "|" + tomlRoot;
        String stamp = com.ucm.toml.NameIndex.stamp(dirs);

        Map<Integer, String> held = NAMES.get(key);
        if (held != null && stamp != null && stamp.equals(STAMPS.get(key))) {
            return held;
        }
        Path store = com.ucm.toml.NameIndex.store(what, tomlRoot);
        Map<Integer, String> stored = com.ucm.toml.NameIndex.load(store, stamp);
        if (stored != null) {
            NAMES.put(key, stored);
            STAMPS.put(key, stamp);
            return stored;
        }

        Map<Integer, String> patched =
                resolve == null ? null : patchOnly(store, stamp, dirs, resolve);
        if (patched != null) {
            NAMES.put(key, patched);
            STAMPS.put(key, stamp);
            return patched;
        }

        Map<Integer, String> built = readAll.get();
        if (built == null) {
            return Map.of();
        }
        com.ucm.toml.NameIndex.save(store, stamp, built, com.ucm.toml.NameIndex.patchIds(dirs));
        NAMES.put(key, built);
        STAMPS.put(key, stamp);
        return built;
    }

    /**
     * A stored index brought up to date by re-resolving the patched ids only.
     *
     * <p>Null whenever that cannot be done safely - no stored index, a stock layer that moved, a
     * folder that would not list - and the caller then reads everything, which is always correct
     * and merely slow.
     *
     * <p>The union of the ids a patch layer holds now and the ids it held when the index was
     * written is what gets re-resolved. The second half is the part that is easy to miss: an id
     * whose patch file has just been deleted appears in neither the new listing nor as a change,
     * and without it the browser would go on showing a name that no longer exists.
     */
    private static Map<Integer, String> patchOnly(
            Path store, String stamp, Path[] dirs, java.util.function.IntFunction<String> resolve) {
        String was = com.ucm.toml.NameIndex.storedStamp(store);
        if (stamp == null || !com.ucm.toml.NameIndex.onlyPatchesMoved(was, stamp)) {
            return null;
        }
        Map<Integer, String> names = com.ucm.toml.NameIndex.loadRegardless(store);
        java.util.Set<Integer> now = com.ucm.toml.NameIndex.patchIds(dirs);
        if (names == null || now == null) {
            return null;
        }
        java.util.Set<Integer> touched =
                new java.util.LinkedHashSet<>(com.ucm.toml.NameIndex.storedPatchIds(store));
        touched.addAll(now);
        for (int id : touched) {
            String name;
            try {
                name = resolve.apply(id);
            } catch (RuntimeException e) {
                return null; // a resolver that cannot cope: read it all
            }
            if (name == null || name.isEmpty()) {
                names.remove(id);
            } else {
                names.put(id, name);
            }
        }
        com.ucm.toml.NameIndex.save(store, stamp, names, now);
        return names;
    }

    public static Map<Integer, String> names(
            String what,
            Path tomlRoot,
            Path[] dirs,
            java.util.function.Supplier<Map<Integer, String>> readAll) {
        return names(what, tomlRoot, dirs, readAll, null);
    }

    /**
     * Records one name the app itself has just written.
     *
     * <p>An editor that saves an item knows the new name already, so making the next reader work it
     * out again is waste - and worse than waste while the editor is open, because the save moves
     * the patch layer's timestamp and every browser would then rebuild off the back of it. Told
     * directly, the index simply stays correct: the entry is replaced, the stamp is taken again now
     * that the file is on disk, and nothing is re-read.
     *
     * <p>Only for names this app wrote. Anything changed underneath us is what the stamp is for.
     *
     * @param name the new name, or null or empty to drop the id - which is what a deleted patch
     *     that had nothing under it comes to
     */
    public static void noteName(String what, Path tomlRoot, Path[] dirs, int id, String name) {
        if (tomlRoot == null || what == null) {
            return;
        }
        String key = what + "|" + tomlRoot;
        Map<Integer, String> held = NAMES.get(key);
        if (held == null) {
            return; // nothing indexed yet; the first read will do it
        }
        if (name == null || name.isEmpty()) {
            held.remove(id);
        } else {
            held.put(id, name);
        }
        String stamp = com.ucm.toml.NameIndex.stamp(dirs);
        if (stamp == null) {
            return;
        }
        STAMPS.put(key, stamp);
        com.ucm.toml.NameIndex.save(
                com.ucm.toml.NameIndex.store(what, tomlRoot),
                stamp,
                held,
                com.ucm.toml.NameIndex.patchIds(dirs));
    }

    /** Drops just the stats, for after this app has written to them. */
    public static void forgetItemStats(File tomlRoot) {
        String key = key(tomlRoot);
        if (key != null) {
            STATS.remove(key);
        }
    }

    /**
     * Drops everything read from one folder.
     *
     * <p>For after something outside this app changes the cache - a repack, a pull - where carrying
     * on with what was parsed before would show the old one. Not needed for edits made through the
     * app: those go through {@link Defs#reread} so the rest of the entry survives.
     */
    public static void forget(File tomlRoot) {
        String key = key(tomlRoot);
        if (key == null) {
            return;
        }
        ITEMS.remove(key);
        ICONS.remove(key);
        NPCS.remove(key);
        OBJECTS.remove(key);
        STATS.remove(key);
        NAMES.keySet().removeIf(k -> k.endsWith("|" + tomlRoot));
        STAMPS.keySet().removeIf(k -> k.endsWith("|" + tomlRoot));
    }

    private static String key(File tomlRoot) {
        if (tomlRoot == null) {
            return null;
        }
        try {
            return tomlRoot.getCanonicalPath();
        } catch (Exception ex) {
            return tomlRoot.getAbsolutePath();
        }
    }
}
