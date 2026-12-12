package com.ucm.toml;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The id-to-name list a browser searches, kept on disk between runs.
 *
 * <p>Reading it out of the cache means parsing every definition file - 57,000 of them for objects -
 * which is seconds of work for a few hundred kilobytes of answer. Doing that once per app start,
 * every start, is the browser's whole cost. Written out, a restart is a directory listing and one
 * file read.
 *
 * <p>Only names. The full definition is still parsed on demand when a row is selected, so nothing
 * here can go stale in a way that shows wrong sizes or models - the worst a stale index can do is
 * search on a name that has since been edited, and the stamp below is what keeps even that from
 * happening in the layer people actually edit.
 */
public final class NameIndex {

    /** Where the indexes live. Not in the cache: this is derived, not source. */
    private static Path home() {
        return Path.of(System.getProperty("user.home"), ".ucm", "index");
    }

    private NameIndex() {}

    /**
     * A fingerprint of the directories an index was built from.
     *
     * <p>Two levels of care, because the two layers differ. A patch layer is small and is the one
     * being edited, so every file's timestamp counts - the point of the index is search, and an
     * object renamed in a patch has to be findable under its new name straight away. The stock
     * layer is tens of thousands of files and nobody edits it in place, so its count and its own
     * directory timestamp are enough; stat-ing all of it would cost more than the read the index
     * exists to avoid.
     *
     * @return null when nothing could be read, which never matches a stored stamp and so always
     *     rebuilds
     */
    public static String stamp(Path[] dirs) {
        if (dirs == null || dirs.length == 0) {
            return null;
        }
        StringBuilder out = new StringBuilder();
        for (Path dir : dirs) {
            if (!Files.isDirectory(dir)) {
                continue;
            }
            boolean stock =
                    Layers.isStock(
                            dir.getParent() == null
                                    ? ""
                                    : String.valueOf(dir.getParent().getFileName()));
            long count = 0;
            long newest = 0;
            try (var listing = Files.list(dir)) {
                for (Path file : (Iterable<Path>) listing::iterator) {
                    count++;
                    if (!stock) {
                        newest = Math.max(newest, file.toFile().lastModified());
                    }
                }
            } catch (IOException e) {
                return null;
            }
            out.append(dir)
                    .append('=')
                    .append(count)
                    .append(':')
                    .append(stock ? dir.toFile().lastModified() : newest)
                    .append(';');
        }
        return out.length() == 0 ? null : out.toString();
    }

    /** Where one browser list's index is written. */
    public static Path store(String what, Path tomlRoot) {
        String key = what + "-" + Integer.toHexString(String.valueOf(tomlRoot).hashCode());
        return home().resolve(key + ".idx");
    }

    /**
     * Reads a stored index, or null when there is none for this stamp.
     *
     * <p>Any problem at all returns null rather than throwing: a cache that cannot be read is a
     * cache that gets rebuilt, and a browser that refuses to open because a derived file is corrupt
     * would be a poor trade for the seconds it saves.
     */
    public static Map<Integer, String> load(Path store, String stamp) {
        if (stamp == null || store == null || !Files.isRegularFile(store)) {
            return null;
        }
        try {
            var lines = Files.readAllLines(store, StandardCharsets.UTF_8);
            if (lines.isEmpty() || !lines.get(0).equals(stamp)) {
                return null;
            }
            Map<Integer, String> names = new LinkedHashMap<>();
            for (int i = 1; i < lines.size(); i++) {
                if (lines.get(i).startsWith("#")) {
                    continue; // metadata, not a name
                }
                int tab = lines.get(i).indexOf('\t');
                if (tab < 0) {
                    continue;
                }
                names.put(
                        Integer.parseInt(lines.get(i).substring(0, tab)),
                        lines.get(i).substring(tab + 1));
            }
            return names;
        } catch (Exception e) {
            return null;
        }
    }

    /** Writes an index. Failure is ignored - the next run just rebuilds. */
    public static void save(Path store, String stamp, Map<Integer, String> names) {
        save(store, stamp, names, null);
    }

    /**
     * Writes an index, remembering which ids a patch layer had a say in.
     *
     * <p>That set is what makes a deletion visible. An edit or an addition turns up in the next
     * listing on its own, but a patch file that has been removed leaves nothing behind to notice -
     * the id has to be resolved again so it falls back to the layer underneath, and the only way to
     * know it is worth resolving is to have written down that a patch owned it.
     */
    public static void save(
            Path store, String stamp, Map<Integer, String> names, java.util.Set<Integer> patchIds) {
        if (stamp == null || store == null) {
            return;
        }
        StringBuilder out = new StringBuilder(names.size() * 24);
        out.append(stamp).append('\n');
        if (patchIds != null) {
            out.append("#patch").append('\t');
            boolean first = true;
            for (Integer id : patchIds) {
                if (!first) {
                    out.append(',');
                }
                out.append(id);
                first = false;
            }
            out.append('\n');
        }
        for (Map.Entry<Integer, String> e : names.entrySet()) {
            if (e.getValue() == null || e.getValue().isEmpty()) {
                continue; // unnamed ids cost bytes and say nothing
            }
            out.append(e.getKey())
                    .append('\t')
                    .append(e.getValue().replace('\n', ' '))
                    .append('\n');
        }
        try {
            Files.createDirectories(store.getParent());
            Files.writeString(store, out, StandardCharsets.UTF_8);
        } catch (IOException ignored) {
            // Derived data. Losing it costs one rebuild, and saying so here
            // would put a failure in front of someone who cannot act on it.
        }
    }

    // --- rebuilding only what moved -----------------------------------------

    /**
     * The ids a patch layer defines, across every non-stock folder given.
     *
     * <p>Small by construction, which is the whole reason this works: this cache's patch layers
     * hold 708, 176, 151, 20 and 1 files against a stock layer of 31,132 items, 14,790 npcs and
     * 57,657 objects. Re-resolving every one of them costs less than a single pass over the stock
     * layer, so there is no need to work out which individual file moved - and not working it out
     * sidesteps every question about how coarse a filesystem's timestamps are.
     *
     * @return null if a folder could not be listed, so the caller reads it all
     */
    public static java.util.Set<Integer> patchIds(Path[] dirs) {
        java.util.Set<Integer> ids = new java.util.LinkedHashSet<>();
        if (dirs == null) {
            return ids;
        }
        for (Path dir : dirs) {
            if (!Files.isDirectory(dir) || isStockDir(dir)) {
                continue;
            }
            try (var listing = Files.list(dir)) {
                for (Path file : (Iterable<Path>) listing::iterator) {
                    Integer id = idOf(file);
                    if (id != null) {
                        ids.add(id);
                    }
                }
            } catch (IOException e) {
                return null;
            }
        }
        return ids;
    }

    /** {@code 1234.toml} to 1234, or null for anything else in the folder. */
    private static Integer idOf(Path file) {
        String name = String.valueOf(file.getFileName());
        int dot = name.indexOf('.');
        if (dot <= 0) {
            return null;
        }
        try {
            return Integer.valueOf(name.substring(0, dot));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static boolean isStockDir(Path dir) {
        Path parent = dir.getParent();
        return Layers.isStock(parent == null ? "" : String.valueOf(parent.getFileName()));
    }

    /**
     * Whether two stamps differ only in their patch layers.
     *
     * <p>A stock layer that has moved means a repack or a pull, and the honest answer to that is to
     * read everything again: it is rare, and being wrong about it would leave the browser searching
     * a cache that no longer exists. A patch layer that has moved is somebody editing, which
     * happens constantly, and is the case worth making fast.
     */
    public static boolean onlyPatchesMoved(String oldStamp, String newStamp) {
        if (oldStamp == null || newStamp == null || oldStamp.equals(newStamp)) {
            return false;
        }
        Map<String, String> was = parts(oldStamp);
        Map<String, String> now = parts(newStamp);
        if (!was.keySet().equals(now.keySet())) {
            return false; // a layer appeared or went away
        }
        for (Map.Entry<String, String> e : was.entrySet()) {
            if (e.getValue().equals(now.get(e.getKey()))) {
                continue;
            }
            if (isStockDir(Path.of(e.getKey()))) {
                return false;
            }
        }
        return true;
    }

    /** Splits a stamp back into its per-folder components. */
    private static Map<String, String> parts(String stamp) {
        Map<String, String> out = new LinkedHashMap<>();
        for (String piece : stamp.split(";")) {
            int eq = piece.lastIndexOf('=');
            if (eq > 0) {
                out.put(piece.substring(0, eq), piece.substring(eq + 1));
            }
        }
        return out;
    }

    /** The stamp an index was written under, or null when there is no index. */
    public static String storedStamp(Path store) {
        if (store == null || !Files.isRegularFile(store)) {
            return null;
        }
        try (var lines = Files.lines(store, StandardCharsets.UTF_8)) {
            return lines.findFirst().orElse(null);
        } catch (Exception e) {
            return null;
        }
    }

    /** The names an index holds, whatever stamp it happens to carry. */
    public static Map<Integer, String> loadRegardless(Path store) {
        return load(store, storedStamp(store));
    }

    /** The patch ids an index recorded, empty when it recorded none. */
    public static java.util.Set<Integer> storedPatchIds(Path store) {
        java.util.Set<Integer> ids = new java.util.LinkedHashSet<>();
        if (store == null || !Files.isRegularFile(store)) {
            return ids;
        }
        try {
            for (String line : Files.readAllLines(store, StandardCharsets.UTF_8)) {
                if (!line.startsWith("#patch")) {
                    continue;
                }
                int tab = line.indexOf('\t');
                if (tab < 0) {
                    break;
                }
                for (String piece : line.substring(tab + 1).split(",")) {
                    if (!piece.isEmpty()) {
                        ids.add(Integer.valueOf(piece));
                    }
                }
                break;
            }
        } catch (Exception e) {
            return ids;
        }
        return ids;
    }
}
