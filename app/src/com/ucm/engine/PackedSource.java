package com.ucm.engine;

import com.ucm.Settings;
import com.ucm.packed.PackedView;
import com.ucm.packed.ServerLayout;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A packed cache in the engine: UCM's TOML view of it ({@link PackedView}, in {@code
 * %LOCALAPPDATA%/UCM/packed}), kept up to date in the background.
 *
 * <p>Refreshed when the engine starts and whenever Settings are saved with a packed cache in use. A
 * first build writes about 220,000 files and takes a couple of minutes; after that only the groups
 * the server's cache changed are redone, which is a moment. Progress goes to the page as {@code
 * packed} events: {@code building} (what, done, total), then {@code done} or {@code failed}.
 */
final class PackedSource {

    /** Building the view reports progress no more often than this. */
    private static final long PROGRESS_EVERY_MS = 400;

    /** What the engine says when something would be saved into the view. */
    static final String READ_ONLY =
            "This cache is read-only in UCM: it is a view of a packed cache, and an edit saved into"
                    + " it would never reach the game. Make the change where the server builds its"
                    + " cache from, or switch Settings to a TOML cache.";

    /**
     * Engine methods that write into the cache, refused while a packed cache is in use. Item and
     * interface saves are not here: they go to the server's customs/items and customs/interfaces
     * (Items, Interfaces), and are refused there when there is no server.
     */
    private static final java.util.Set<String> WRITES =
            java.util.Set.of(
                    "world.setOptions",
                    "library.place",
                    "library.placeSet",
                    "login.replaceSprite",
                    "login.replaceBackground");

    /**
     * What the map library says while a packed cache is in use: its maps are kept and exported,
     * never placed.
     */
    static final String NO_PLACING =
            "The packed cache is read-only, so maps are not placed over its regions here. Export"
                    + " them as a .pack for the server, or switch Settings to a TOML cache to place"
                    + " them.";

    private volatile boolean building;
    private volatile Map<String, Object> last;

    /**
     * Refuses [method] when it would write into the view. World saves are checked by World itself.
     */
    static void guard(String method) {
        if (Settings.usePacked() && WRITES.contains(method)) throw new Engine.Refused(READ_ONLY);
    }

    /** Whether [file] is inside the view while a packed cache is in use, and so read-only. */
    static boolean inView(Path file) {
        return Settings.usePacked()
                && file != null
                && file.toAbsolutePath()
                        .normalize()
                        .startsWith(PackedView.tomlRoot().toAbsolutePath().normalize());
    }

    /**
     * The packed cache itself, the folder the game reads, for the page to show instead of the
     * view's own files; null when it cannot be found.
     */
    static String sourcePath() {
        Path source = source();
        return source == null ? null : source.toString();
    }

    static Path source() {
        return Settings.packedCache() == null ? null : layout().clientCache();
    }

    /**
     * Where the server around the packed cache keeps everything: found from the folder chosen in
     * Settings, with the paths set there by hand. Worked out again on every call, as the server's
     * folders change under UCM (a first start builds the caches).
     */
    static ServerLayout layout() {
        Map<String, Path> set = new LinkedHashMap<>();
        for (Map.Entry<String, java.io.File> e : Settings.serverLayout().entrySet())
            set.put(e.getKey(), e.getValue().toPath());
        return ServerLayout.of(
                Settings.packedCache() == null ? null : Settings.packedCache().toPath(), set);
    }

    /**
     * The layout while a packed cache with a client cache is in use; null otherwise, when nothing
     * is saved.
     */
    private static ServerLayout inUse() {
        if (!Settings.usePacked()) return null;
        ServerLayout l = layout();
        return l.clientCache() == null ? null : l;
    }

    /** [file] as messages name it: relative to the server folder, else in full. */
    static String shown(Path file) {
        return layout().display(file);
    }

    /**
     * Where Item Manager saves go while a packed cache is in use: the server's customs/items, or
     * null (read-only).
     */
    static Path customItems() {
        ServerLayout l = inUse();
        return l == null ? null : l.customItems();
    }

    /**
     * Where Interface Editor saves go while a packed cache is in use: the server's
     * customs/interfaces, or null (read-only).
     */
    static Path customInterfaces() {
        ServerLayout l = inUse();
        return l == null ? null : l.customInterfaces();
    }

    /**
     * Where new objects go (the Model Viewer's Use as object): the server's customs/objects, or
     * null.
     */
    static Path customObjects() {
        ServerLayout l = inUse();
        return l == null ? null : l.customObjects();
    }

    /**
     * Where their models go, and where custom items' models are: the server's customs/models, or
     * null.
     */
    static Path customModels() {
        ServerLayout l = inUse();
        return l == null ? null : l.customModels();
    }

    /**
     * The server's symbol names, which custom items may use for the items they copy and for params.
     */
    static Path symbols() {
        return Settings.packedCache() == null ? null : layout().symbols();
    }

    /**
     * Where World Editor saves go while a packed cache is in use: the {@code customs/maps} of the
     * server that builds it, which the server packs over the vanilla cache at its next start
     * ({@link CustomMaps}). Null when the packed cache was chosen on its own, with no server around
     * it: then the view stays read-only.
     */
    static Path customMaps() {
        ServerLayout l = inUse();
        return l == null ? null : l.customMaps();
    }

    /** The vanilla cache beside the packed one, which custom maps are measured against. */
    static Path vanilla() {
        if (Settings.packedCache() == null) return null;
        ServerLayout l = layout();
        return l.clientCache() == null ? null : l.vanillaCache();
    }

    Map<String, Object> state() {
        Map<String, Object> out = new LinkedHashMap<>();
        Path chosen = Settings.packedCache() == null ? null : Settings.packedCache().toPath();
        Path source = chosen == null ? null : layout().clientCache();
        out.put("use", Settings.usePacked());
        out.put("path", chosen == null ? null : chosen.toString());
        out.put("source", source == null ? null : source.toString());
        out.put("view", PackedView.home().toString());
        out.put("building", building);
        out.put("last", last);
        return out;
    }

    /** Starts a refresh unless one is running; answers at once, progress follows as events. */
    Map<String, Object> refresh() {
        if (!Settings.usePacked())
            throw new Engine.Refused("Choose the packed cache in Settings first");
        synchronized (this) {
            if (building) return state();
            building = true;
        }
        Thread t = new Thread(this::run, "packed-view");
        t.setDaemon(true);
        t.start();
        return state();
    }

    private void run() {
        Path chosen = Settings.packedCache().toPath();
        try {
            // The client cache as Settings has it: found in the chosen folder, or set by hand.
            // PackedView takes a
            // cache folder as itself, so the view is built from whichever it is.
            Path source = layout().clientCache();
            if (source == null) {
                finish(
                        "failed",
                        "No packed cache in "
                                + chosen
                                + ". Choose the cache folder itself (main_file_cache.dat2), or a"
                                + " server folder that builds .data/cache/client, after starting"
                                + " that server once. A server that keeps its cache elsewhere: set"
                                + " Client cache under Server paths.",
                        0);
                return;
            }
            if (!PackedView.stale(source)) {
                finish("done", "The cache is up to date", 0);
                return;
            }
            long[] lastSent = {0};
            Engine.event(
                    "packed",
                    Map.of(
                            "phase",
                            "building",
                            "what",
                            "Reading the packed cache",
                            "done",
                            0,
                            "total",
                            0));
            PackedView.Result r =
                    PackedView.build(
                            source,
                            (what, done, total) -> {
                                long now = System.currentTimeMillis();
                                if (now - lastSent[0] < PROGRESS_EVERY_MS) return;
                                lastSent[0] = now;
                                Engine.event(
                                        "packed",
                                        Map.of(
                                                "phase",
                                                "building",
                                                "what",
                                                what,
                                                "done",
                                                done,
                                                "total",
                                                total));
                            });
            String said =
                    r.written == 0
                            ? "The cache is up to date"
                            : "Cache view updated: "
                                    + String.format("%,d", r.written)
                                    + " files written";
            // The Item Manager may have read its list while the item folder was being rewritten.
            if (r.written > 0) {
                Engine.ITEMS.viewRebuilt();
                Engine.NPCS.viewRebuilt();
            }
            finish("done", said, r.problems.size());
        } catch (Exception e) {
            finish("failed", "The packed cache could not be read: " + e.getMessage(), 0);
        }
    }

    private void finish(String phase, String said, int problems) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("phase", phase);
        out.put("said", said);
        out.put("problems", problems);
        last = out;
        building = false;
        Engine.event("packed", out);
    }
}
