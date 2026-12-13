package com.ucm.packed;

import com.ucm.cache.Js5Cache;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Where a server keeps everything UCM reads and writes while a packed cache is in use: its client
 * cache, the caches beside it, its symbols, its customs folders and its data files.
 *
 * <p>Each path is found where the default server layout keeps it ({@code .data/cache/client},
 * {@code customs/items}, {@code data/drops} and so on), unless Settings names it somewhere else. A
 * server laid out differently then gets every editor, as long as its files are in the same formats:
 * this moves where UCM looks, not what it reads.
 *
 * <p>The static helpers that used to work these out one by one ({@link CustomMaps#folderFor},
 * {@link CustomItems#folderFor}, {@link CustomNpcs#gameCacheFor} ...) are {@link #defaults} now, so
 * their test suites prove the defaults did not move.
 */
public final class ServerLayout {

    /** A server's client cache is {@code .data/cache/client}: three folders deep at least. */
    private static final int CLIENT_CACHE_DEPTH = 3;

    /** What a path is, which decides when it counts as there. */
    public enum Kind {
        /** A packed cache: main_file_cache.dat2 and idx255. */
        CACHE,
        /** A folder that has to exist. */
        FOLDER,
        /**
         * A folder UCM saves into, made at the first save: it counts as there when the folder
         * holding it is.
         */
        SAVES,
        /** One file. */
        FILE
    }

    /**
     * One path Settings can set: [id] is its key in Settings and on the page, [group] its heading
     * there, [standard] where it is found by default (from the server folder, or beside the client
     * cache for the other caches), [uses] what reads or writes it, and [without] what stops working
     * when it is not there.
     */
    public record Key(
            String id,
            String group,
            String label,
            Kind kind,
            String standard,
            String uses,
            String without) {}

    public static final List<Key> KEYS =
            List.of(
                    new Key(
                            "server",
                            "server",
                            "Server folder",
                            Kind.FOLDER,
                            "the folder holding .data/cache/client",
                            "Every path below is found from here unless you set it",
                            "Not found: edits are not saved, so the cache opens read-only. Choose"
                                    + " the server folder"),
                    new Key(
                            "client",
                            "server",
                            "Client cache",
                            Kind.CACHE,
                            ".data/cache/client",
                            "What the editors show: the cache the server builds at startup",
                            "Not found: start the server once so it builds its cache, or choose the"
                                    + " cache folder"),
                    new Key(
                            "game",
                            "server",
                            "Game cache",
                            Kind.FOLDER,
                            ".data/cache/game",
                            "NPC stats and behaviour, tradeability, and the game's own NPC spawns",
                            "Not found: the NPC Manager has no stats, and the World Editor shows"
                                    + " only spawns.json's NPCs"),
                    new Key(
                            "vanilla",
                            "server",
                            "Vanilla cache",
                            Kind.CACHE,
                            ".data/cache/vanilla",
                            "What custom maps and interfaces are measured against when saved",
                            "Not found: the World Editor and Interface Editor cannot save"),
                    new Key(
                            "symbols",
                            "server",
                            "Symbols",
                            Kind.FOLDER,
                            ".data/symbols",
                            "The names items, NPCs and params go by (obj.sym, npc.sym, param.sym)",
                            "Not found: UCM cannot name items, NPCs and params the way the server"
                                    + " does"),
                    new Key(
                            "maps",
                            "customs",
                            "Maps",
                            Kind.SAVES,
                            "customs/maps",
                            "World Editor saves regions here",
                            "No customs folder: the World Editor is read-only"),
                    new Key(
                            "items",
                            "customs",
                            "Items",
                            Kind.SAVES,
                            "customs/items",
                            "Item Manager saves custom items here",
                            "No customs folder: the Item Manager is read-only"),
                    new Key(
                            "npcs",
                            "customs",
                            "NPCs",
                            Kind.SAVES,
                            "customs/npcs",
                            "NPC Manager saves custom NPCs here",
                            "No customs folder: the NPC Manager is read-only"),
                    new Key(
                            "objects",
                            "customs",
                            "Objects",
                            Kind.SAVES,
                            "customs/objects",
                            "Model Viewer saves new objects here",
                            "No customs folder: the Model Viewer cannot make objects"),
                    new Key(
                            "models",
                            "customs",
                            "Models",
                            Kind.SAVES,
                            "customs/models",
                            "Model Viewer saves their models here, and custom items may use them",
                            "No customs folder: the Model Viewer cannot make objects"),
                    new Key(
                            "interfaces",
                            "customs",
                            "Interfaces",
                            Kind.SAVES,
                            "customs/interfaces",
                            "Interface Editor saves here, with new sprites in its sprites folder",
                            "No customs folder: the Interface Editor is read-only"),
                    new Key(
                            "drops",
                            "data",
                            "Drop tables",
                            Kind.FOLDER,
                            "data/drops",
                            "Drop Table Editor and the NPC Manager's drops; mystery boxes in its"
                                    + " caskets folder",
                            "Not found: no Drop Table Editor, and the NPC Manager shows no drops"),
                    new Key(
                            "npcData",
                            "data",
                            "NPC spawns",
                            Kind.FOLDER,
                            "data/npcs",
                            "World Editor saves NPC spawns here (spawns.json and removed.json)",
                            "Not found: the World Editor shows only the game cache's NPCs"),
                    new Key(
                            "combat",
                            "data",
                            "NPC combat",
                            Kind.FOLDER,
                            "data/combat",
                            "NPC Manager reads attacks, immunities and attributes here",
                            "Not found: the NPC Manager shows no attacks or immunities"),
                    new Key(
                            "untradeables",
                            "data",
                            "Untradeables",
                            Kind.FILE,
                            "data/items/untradeables.json",
                            "Item Manager reads which items the server keeps untradeable",
                            "Not found: tradeability comes from the game cache alone"),
                    new Key(
                            "pets",
                            "data",
                            "Pets",
                            Kind.FILE,
                            "data/pets/pets.json",
                            "Item Manager counts pet items as untradeable, as the server does",
                            "Not found: pet items are not counted as untradeable"),
                    new Key(
                            "shops",
                            "data",
                            "Shops",
                            Kind.FOLDER,
                            "data/shops",
                            "Shop Manager edits the shops here, one JSON file each",
                            "Not found: the Shop Manager asks for a folder of shop files"),
                    new Key(
                            "shopLinks",
                            "data",
                            "Shop links",
                            Kind.FILE,
                            "data/shop-links.json",
                            "Shop Manager links NPCs and objects to shops here, for a server that"
                                    + " reads them from it",
                            "Not found: the Shop Manager edits shops without linking them"),
                    new Key(
                            "scripts",
                            "data",
                            "Scripts",
                            Kind.FOLDER,
                            "src/main/kotlin",
                            "Searched with data and customs before a delete, for uses of a symbol",
                            "Not found: a delete checks only data and customs for uses"));

    private static final Map<String, Key> BY_ID = new LinkedHashMap<>();

    static {
        for (Key k : KEYS) BY_ID.put(k.id, k);
    }

    private final Path chosen;
    private final Map<String, Path> set;
    private final Map<String, Path> standard = new LinkedHashMap<>();

    /**
     * Whether the client cache was given as such (defaults), so it is used without checking it is
     * one.
     */
    private final boolean given;

    private ServerLayout(Path chosen, Path client, Map<String, Path> overrides) {
        this.chosen = abs(chosen);
        this.given = client != null;
        Map<String, Path> s = new LinkedHashMap<>();
        if (overrides != null) {
            for (Map.Entry<String, Path> e : overrides.entrySet()) {
                if (BY_ID.containsKey(e.getKey()) && e.getValue() != null)
                    s.put(e.getKey(), abs(e.getValue()));
            }
        }
        this.set = s;

        Path found = client != null ? abs(client) : abs(PackedView.source(this.chosen));
        standard.put("client", found);
        Path c = path("client");
        standard.put("server", serverFor(c, this.chosen));
        Path server = path("server");
        standard.put("game", c == null ? null : c.resolveSibling("game"));
        standard.put("vanilla", c == null ? null : c.resolveSibling("vanilla"));
        // The server's .data/symbols; for a cache with no server around it, the same place relative
        // to the cache.
        Path up = c == null || c.getParent() == null ? null : c.getParent().getParent();
        standard.put(
                "symbols",
                server != null
                        ? server.resolve(".data").resolve("symbols")
                        : up == null ? null : up.resolve("symbols"));
        // A customs folder is the sign of a server UCM can save into: without one, the editors stay
        // read-only.
        boolean customs = server != null && Files.isDirectory(server.resolve("customs"));
        for (Key k : KEYS) {
            if (standard.containsKey(k.id)) continue;
            if (k.group.equals("customs"))
                standard.put(k.id, customs ? server.resolve(k.standard) : null);
            else standard.put(k.id, server == null ? null : server.resolve(k.standard));
        }
    }

    /**
     * The layout for the folder chosen in Settings ([chosen], a cache or a server folder) with
     * [overrides] set.
     */
    public static ServerLayout of(Path chosen, Map<String, Path> overrides) {
        return new ServerLayout(chosen, null, overrides);
    }

    /**
     * The default layout around [clientCache], with nothing set: what every path was before it
     * could be set.
     */
    public static ServerLayout defaults(Path clientCache) {
        return new ServerLayout(null, clientCache, Map.of());
    }

    /**
     * The server folder for client cache [client]: three folders up from a {@code
     * .data/cache/client}, else the folder chosen in Settings when it is not a cache itself (a
     * server whose cache is elsewhere, set by hand).
     */
    private static Path serverFor(Path client, Path chosen) {
        if (client != null
                && client.getNameCount() >= CLIENT_CACHE_DEPTH
                && client.getFileName().toString().equalsIgnoreCase("client")
                && client.getParent().getFileName().toString().equalsIgnoreCase("cache")
                && client.getParent()
                        .getParent()
                        .getFileName()
                        .toString()
                        .equalsIgnoreCase(".data")) {
            return client.getParent().getParent().getParent();
        }
        if (chosen != null && Files.isDirectory(chosen) && !Js5Cache.isCache(chosen)) return chosen;
        return null;
    }

    private static Path abs(Path p) {
        return p == null ? null : p.toAbsolutePath().normalize();
    }

    // --- each path ---------------------------------------------------------------------------

    /**
     * Where [id] is: as set, else as found. Null when there is nowhere to look (no server folder).
     */
    public Path path(String id) {
        Path s = set.get(id);
        return s != null ? s : standard.get(id);
    }

    /** Whether [id] was set in Settings rather than found. */
    public boolean isSet(String id) {
        return set.containsKey(id);
    }

    /** Where [id] would be found if it were not set. */
    public Path found(String id) {
        return standard.get(id);
    }

    /**
     * Whether [id] is there, as its kind needs: a cache, a folder, a file, or for a folder UCM
     * saves into, its parent.
     */
    public boolean present(String id) {
        Path p = path(id);
        if (p == null) return false;
        return switch (BY_ID.get(id).kind) {
            case CACHE -> Js5Cache.isCache(p);
            case FOLDER -> Files.isDirectory(p);
            case FILE -> Files.isRegularFile(p);
            case SAVES ->
                    Files.isDirectory(p)
                            || p.getParent() != null && Files.isDirectory(p.getParent());
        };
    }

    /**
     * The cache the editors show; null when there is none. A cache given to {@link #defaults} is
     * taken as it is.
     */
    public Path clientCache() {
        Path p = path("client");
        return p != null && (given && !isSet("client") || Js5Cache.isCache(p)) ? p : null;
    }

    /** The server folder; null for a cache with no server around it. */
    public Path server() {
        return present("server") ? path("server") : null;
    }

    /** The server's own cache (stats, params, behaviour), or null when it is not there. */
    public Path gameCache() {
        return present("game") ? path("game") : null;
    }

    /**
     * The vanilla cache custom maps and interfaces are measured against, or null when it is not
     * there.
     */
    public Path vanillaCache() {
        return present("vanilla") ? path("vanilla") : null;
    }

    /** Where obj.sym, npc.sym and param.sym are; may not exist, as then nothing is named. */
    public Path symbols() {
        return path("symbols");
    }

    /** The folder the World Editor saves into, or null when the server has none (read-only). */
    public Path customMaps() {
        return saves("maps");
    }

    public Path customItems() {
        return saves("items");
    }

    public Path customNpcs() {
        return saves("npcs");
    }

    public Path customObjects() {
        return saves("objects");
    }

    public Path customModels() {
        return saves("models");
    }

    public Path customInterfaces() {
        return saves("interfaces");
    }

    /**
     * A folder saves go into: found only with a customs folder; set, wherever its parent folder
     * exists.
     */
    private Path saves(String id) {
        if (!isSet(id)) return path(id);
        return present(id) ? path(id) : null;
    }

    /** The drop tables folder, or null when it is not there. */
    public Path drops() {
        return present("drops") ? path("drops") : null;
    }

    /**
     * The mystery boxes' tables, {@code caskets} in the drop tables folder; null when there are
     * none.
     */
    public Path caskets() {
        Path d = drops();
        Path c = d == null ? null : d.resolve("caskets");
        return c != null && Files.isDirectory(c) ? c : null;
    }

    /** Where spawns.json and removed.json are; null without a server. */
    public Path npcData() {
        return path("npcData");
    }

    /** data/combat; null without a server. */
    public Path combat() {
        return path("combat");
    }

    /** untradeables.json; null without a server. */
    public Path untradeables() {
        return path("untradeables");
    }

    /** pets.json; null without a server. */
    public Path pets() {
        return path("pets");
    }

    /** The shops folder, or null when it is not there. */
    public Path shops() {
        return present("shops") ? path("shops") : null;
    }

    /** The shop links file, or null when the server has none (it does not link shops by file). */
    public Path shopLinks() {
        return present("shopLinks") ? path("shopLinks") : null;
    }

    /** The server's Kotlin sources, or null when they are not there (a server run from a jar). */
    public Path scripts() {
        return present("scripts") ? path("scripts") : null;
    }

    /**
     * The folders a delete searches for uses of a symbol: the server's data, customs and Kotlin
     * scripts, and any data or customs folder set somewhere outside them. A folder inside one
     * already listed is not listed again.
     */
    public List<Path> searched() {
        List<Path> wanted = new ArrayList<>();
        Path server = server();
        if (server != null) {
            wanted.add(server.resolve("data"));
            wanted.add(server.resolve("customs"));
        }
        wanted.add(path("scripts"));
        for (Key k : KEYS) {
            if (!isSet(k.id) || !(k.group.equals("customs") || k.group.equals("data"))) continue;
            Path p = path(k.id);
            wanted.add(k.kind == Kind.FILE ? p.getParent() : p);
        }
        List<Path> out = new ArrayList<>();
        for (Path p : wanted) {
            if (p == null || !Files.isDirectory(p)) continue;
            if (out.stream().anyMatch(p::startsWith)) continue;
            out.removeIf(q -> q.startsWith(p));
            out.add(p);
        }
        return out;
    }

    /**
     * [file] as messages name it: relative to the server folder with forward slashes ({@code
     * customs/items/x.json}), or in full when it is outside it.
     */
    public String display(Path file) {
        if (file == null) return null;
        Path f = abs(file);
        Path server = server();
        if (server != null && f.startsWith(server) && !f.equals(server))
            return server.relativize(f).toString().replace('\\', '/');
        return f.toString();
    }

    /**
     * Where [id] is, as messages name it ({@code data/npcs}); where it would be when there is no
     * server to look in.
     */
    public String where(String id) {
        Path p = path(id);
        return p == null ? BY_ID.get(id).standard : display(p);
    }

    /**
     * Equal when every path is: an editor that read one layout can tell when Settings moved
     * something.
     */
    @Override
    public boolean equals(Object o) {
        return o instanceof ServerLayout l
                && java.util.Objects.equals(chosen, l.chosen)
                && set.equals(l.set)
                && standard.equals(l.standard);
    }

    @Override
    public int hashCode() {
        return java.util.Objects.hash(chosen, set, standard);
    }

    public static Key key(String id) {
        return BY_ID.get(id);
    }
}
