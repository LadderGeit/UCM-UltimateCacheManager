package com.ucm.engine;

import static com.ucm.engine.Encode.b64;

import com.ucm.FileNames;
import com.ucm.Settings;
import com.ucm.cache.CacheIndex;
import com.ucm.cache.Js5Cache;
import com.ucm.item.ItemCache;
import com.ucm.model.Poses;
import com.ucm.model.rl.ModelDefinition;
import com.ucm.model.rl.ModelMerge;
import com.ucm.packed.CustomNpcs;
import com.ucm.packed.JsonText;
import com.ucm.packed.PackedView;
import com.ucm.packed.ShopLinks;
import com.ucm.render.GroundTextures;
import com.ucm.render.Models3D;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.stream.Stream;

/**
 * The NPC Manager, from the engine's side: a server's npcs, and its new ones in {@code
 * customs/npcs}.
 *
 * <p>It works only on a packed cache with its server around it, because a new npc is the server's
 * (its CustomNpcs.kt): a copy of a game npc under an id from 60000, with its file's fields written
 * over it. Game npcs are shown and never changed; Duplicate or Save as makes a custom one from
 * them. What is shown is built the way the server builds it ({@link CustomNpcs#patch}), so an edit
 * shows before the server's next start:
 *
 * <ul>
 *   <li>the look from the server's client cache ({@code .data/cache/client}), the game npc's
 *       definition with the fields written over it;
 *   <li>levels, bonuses and behaviour from its game cache ({@code .data/cache/game}), which holds
 *       what only the server reads;
 *   <li>attacks, immunities and attributes from {@code data/combat}, a custom npc's own or else its
 *       game npc's;
 *   <li>drop tables from {@code data/drops}, spawns from {@code data/npcs/spawns.json}.
 * </ul>
 *
 * <p>Undo is snapshots of the open npc's fields. Save writes only the fields that changed, in place
 * in its file.
 */
final class Npcs {

    /** An npc's page lists this many of its spawns; the rest are only counted. */
    private static final int SPAWNS_SHOWN = 5;

    static final String EDITOR_ID = "npc-editor";
    private static final int MAX_UNDO = 100;

    static final String NO_SERVER =
            "The NPC Manager edits a server's npcs: in Settings, use the packed cache a server"
                + " builds (its .data/cache/client), with the server's customs folder around it.";

    // --- where ---------------------------------------------------------------------------

    private Path source;

    /** Where the server keeps its files, as Settings had it when [source] was read. */
    private com.ucm.packed.ServerLayout layout;

    private Path folder;
    private Map<Integer, byte[]> client = Map.of();
    private Map<Integer, byte[]> game = Map.of();
    private Map<Integer, String> gameNames = Map.of();

    /**
     * Which game npcs carry each param (ParamInfo), read from [game] the first time a row needs it.
     */
    private Map<Integer, ParamInfo.Use> paramUses;

    private CustomNpcs.Symbols symbols = new CustomNpcs.Symbols();
    private Map<Integer, CustomNpcs.Entry> customs = Map.of();

    /** data/combat's three files by npc id, each read again when it changes. */
    private final Map<String, Object[]> combatFiles = new HashMap<>();

    /**
     * data/drops: which tables name each npc, by symbol or id, and the folder's stamp when read.
     */
    private Map<String, List<String>> tablesByNpc = Map.of();

    private String dropsStamp = "";

    /** Where the server places each npc, by id, and its files' stamp when read. */
    private Map<Integer, List<int[]>> spawnIndex;

    private String spawnStamp = "";

    // --- the open npc --------------------------------------------------------------------

    private Integer current;

    /** The open custom npc's fields as saved, and as edited; null for a game npc. */
    private Map<String, Object> saved;

    private Map<String, Object> fields;

    /**
     * What the next save does to data/drops for the open custom npc, in the order chosen: {kind,
     * table} with kind "share" (the table names it too) or "copy" (a new table from it names only
     * this npc). Chosen like any other change, so Save writes it, Undo takes it back and leaving
     * without saving leaves the tables alone.
     */
    private List<Map<String, Object>> dropPlan = new ArrayList<>();

    private final Deque<Snapshot> undo = new ArrayDeque<>();
    private final Deque<Snapshot> redo = new ArrayDeque<>();
    private int version;

    /** One step of undo: the fields and the drop table choices as they were. */
    private record Snapshot(Map<String, Object> fields, List<Map<String, Object>> dropPlan) {}

    private Snapshot snapshot() {
        return new Snapshot(copy(fields), copy(dropPlan));
    }

    private void restore(Snapshot s) {
        fields = s.fields();
        dropPlan = s.dropPlan();
    }

    private void follow() {
        com.ucm.packed.ServerLayout l = Settings.usePacked() ? PackedSource.layout() : null;
        Path now = l == null ? null : l.clientCache();
        if (Objects.equals(now, source) && Objects.equals(l, layout)) return;
        source = now;
        layout = l;
        forget();
    }

    /** Drops what was read from the caches; the next call reads them again. */
    private void forget() {
        client = Map.of();
        game = Map.of();
        gameNames = Map.of();
        spawnIndex = null;
        current = null;
        saved = fields = null;
        dropPlan = new ArrayList<>();
        undo.clear();
        redo.clear();
        folder = source == null ? null : layout.customNpcs();
    }

    /**
     * The server's caches changed under the view (PackedSource rebuilt it): a start of the server
     * packed the custom npcs into its client cache. The open npc and its edits stay.
     */
    synchronized void viewRebuilt() {
        if (source == null) return;
        client = Map.of();
        game = Map.of();
        gameNames = Map.of();
        paramUses = null;
        Engine.event("npcs.reloaded", Map.of());
    }

    private void need() throws IOException {
        follow();
        if (source == null || folder == null) throw new Engine.Refused(NO_SERVER);
        if (client.isEmpty()) {
            try (Js5Cache c = Js5Cache.open(source)) {
                client = c.files(CacheIndex.CONFIG, CacheIndex.Config.NPCS);
            }
            Path gameCache = layout.gameCache();
            if (gameCache != null) {
                try (Js5Cache g = Js5Cache.open(gameCache)) {
                    game = g.files(CacheIndex.CONFIG, CacheIndex.Config.NPCS);
                }
            }
            Map<Integer, String> names = new HashMap<>();
            for (Map.Entry<Integer, byte[]> e : client.entrySet()) {
                if (e.getKey() >= CustomNpcs.FIRST_ID) continue;
                try {
                    names.put(e.getKey(), CustomNpcs.decode(e.getValue()).name);
                } catch (RuntimeException bad) {
                    names.put(e.getKey(), "?");
                }
            }
            gameNames = names;
        }
        readCustoms();
    }

    /**
     * The attack, defend and death animations the server plays for npc [id] (its game cache's
     * params 65500-65502, as the NPC Manager shows them), for the Browser's preview: a custom npc's
     * as its saved file makes them. Empty without a server's game cache, or for an npc it does not
     * know.
     */
    synchronized Map<String, Integer> serverAnims(int id) {
        Map<String, Integer> out = new LinkedHashMap<>();
        try {
            need();
            CustomNpcs.Entry custom = customs.get(id);
            byte[] bytes =
                    game.get(custom == null ? id : CustomNpcs.copyFromOf(custom.fields, symbols));
            if (bytes != null && custom != null)
                bytes = CustomNpcs.patch(bytes, custom.fields, true, symbols);
            if (bytes == null) return out;
            CustomNpcs.ServerDef d = CustomNpcs.decode(bytes);
            for (Map.Entry<String, Integer> e : CustomNpcs.ANIM_PARAMS.entrySet()) {
                if (d.params.get(e.getValue()) instanceof Integer seq && seq >= 0)
                    out.put(e.getKey(), seq);
            }
        } catch (IOException | RuntimeException e) {
            // No server, or a custom npc whose file is broken: the Browser shows what the client
            // cache holds.
            out.clear();
        }
        return out;
    }

    /** customs/npcs and the names, read again on every call: files are written by hand too. */
    private void readCustoms() throws IOException {
        try {
            customs = CustomNpcs.load(folder);
            symbols = CustomNpcs.Symbols.read(PackedSource.symbols(), folder);
        } catch (CustomNpcs.Refused e) {
            throw new Engine.Refused(e.getMessage());
        }
    }

    // --- the list ------------------------------------------------------------------------

    synchronized Map<String, Object> state() {
        follow();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ready", source != null && folder != null);
        out.put("reason", source != null && folder != null ? null : NO_SERVER);
        out.put("folder", folder == null ? null : folder.toString());
        out.put("open", current);
        out.put("dirty", dirty());
        return out;
    }

    /** Every npc: the game's by id, then the custom ones, as lists in step. */
    synchronized Map<String, Object> list() throws IOException {
        need();
        List<Integer> ids = new ArrayList<>(new TreeMap<>(gameNames).keySet());
        List<Object> names = new ArrayList<>();
        List<Object> syms = new ArrayList<>();
        for (int id : ids) {
            names.add(gameNames.get(id));
            syms.add(symbols.npcNames.getOrDefault(id, ""));
        }
        List<Integer> custom = new ArrayList<>();
        for (CustomNpcs.Entry e : customs.values()) {
            ids.add(e.id);
            custom.add(e.id);
            names.add(nameOf(e.id, e.fields));
            syms.add(e.fields.get("symbol") instanceof String s ? s : "");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ids", ids);
        out.put("names", names);
        out.put("symbols", syms);
        out.put("custom", custom);
        return out;
    }

    private String nameOf(int id, Map<String, Object> f) {
        if (f.get("name") instanceof String n) return n;
        try {
            return gameNames.getOrDefault(CustomNpcs.copyFromOf(f, symbols), "?");
        } catch (CustomNpcs.Refused e) {
            return "?";
        }
    }

    // --- the open npc --------------------------------------------------------------------

    synchronized Map<String, Object> open(int id) throws IOException {
        need();
        CustomNpcs.Entry e = customs.get(id);
        if (e == null && !gameNames.containsKey(id))
            throw new Engine.Refused("There is no npc " + id);
        current = id;
        saved = e == null ? null : copy(e.fields);
        fields = e == null ? null : copy(e.fields);
        dropPlan = new ArrayList<>();
        undo.clear();
        redo.clear();
        version++;
        return document();
    }

    private boolean custom() {
        return fields != null;
    }

    private boolean dirty() {
        return fields != null && (!fields.equals(saved) || !dropPlan.isEmpty());
    }

    /** The open npc's client definition: what the game draws. */
    private byte[] clientBytes() {
        if (!custom()) return client.get(current);
        int from = CustomNpcs.copyFromOf(fields, symbols);
        byte[] raw = client.get(from);
        if (raw == null) throw new CustomNpcs.Refused("There is no npc " + from + " to copy");
        return CustomNpcs.patch(raw, fields, false, symbols);
    }

    /** The open npc's server definition, or null without a game cache. */
    private byte[] serverBytes() {
        if (!custom()) return game.get(current);
        byte[] raw = game.get(CustomNpcs.copyFromOf(fields, symbols));
        return raw == null ? null : CustomNpcs.patch(raw, fields, true, symbols);
    }

    synchronized Map<String, Object> document() throws IOException {
        if (current == null) return null;
        Map<String, Object> out = new LinkedHashMap<>();
        int id = current;
        out.put("id", id);
        out.put("version", version);
        out.put("custom", custom());
        out.put("dirty", dirty());
        out.put("canUndo", !undo.isEmpty());
        out.put("canRedo", !redo.isEmpty());
        out.put("fields", fields);
        String symbol =
                custom()
                        ? (fields.get("symbol") instanceof String s ? s : null)
                        : symbols.npcNames.get(id);
        out.put("symbol", symbol);
        Integer copyFrom = null;
        if (custom()) {
            CustomNpcs.Entry e = customs.get(id);
            out.put("file", e == null ? null : layout.display(e.file));
            out.put("problem", CustomNpcs.problem(fields, symbols, customs));
            try {
                copyFrom = CustomNpcs.copyFromOf(fields, symbols);
                out.put(
                        "copyFrom",
                        Map.of(
                                "id",
                                copyFrom,
                                "name",
                                gameNames.getOrDefault(copyFrom, "?"),
                                "symbol",
                                symbols.npcNames.getOrDefault(copyFrom, "")));
            } catch (CustomNpcs.Refused e2) {
                out.put("copyFrom", null);
            }
        }
        CustomNpcs.ServerDef look;
        CustomNpcs.ServerDef srv;
        try {
            look = CustomNpcs.decode(clientBytes());
            byte[] s = serverBytes();
            srv = s == null ? null : CustomNpcs.decode(s);
        } catch (CustomNpcs.Refused e) {
            // The copied npc is unknown: the fields are still shown, so the copyFrom can be put
            // right.
            out.put("problem", e.getMessage());
            return out;
        }
        out.put("look", look(look));
        out.put("server", srv == null ? null : server(srv));

        int combatId = copyFrom != null && !(fields.get("combat") instanceof Map) ? copyFrom : id;
        out.put(
                "combat",
                Map.of(
                        "own",
                        combatId == id,
                        "entry",
                        custom() && fields.get("combat") instanceof Map<?, ?> m
                                ? m
                                : orNull(combatEntry("monster_combat.json", combatId))));
        int immuneId =
                copyFrom != null && !(fields.get("immunities") instanceof Map) ? copyFrom : id;
        out.put(
                "immunities",
                Map.of(
                        "own",
                        immuneId == id,
                        "entry",
                        custom() && fields.get("immunities") instanceof Map<?, ?> m
                                ? m
                                : orNull(combatEntry("npc_immunities.json", immuneId))));
        boolean ownAttributes = !custom() || fields.get("attributes") instanceof List;
        out.put(
                "attributes",
                Map.of(
                        "own",
                        ownAttributes,
                        "list",
                        custom() && fields.get("attributes") instanceof List<?> l
                                ? l
                                : attributesOf(copyFrom != null ? copyFrom : id)));
        out.put("attributeKinds", attributeKinds());

        out.put("drops", tablesNaming(symbol, id));
        out.put("dropPlan", dropPlan);
        if (copyFrom != null)
            out.put("copyFromDrops", tablesNaming(symbols.npcNames.get(copyFrom), copyFrom));
        out.put("spawns", spawns(id));
        out.put("shops", shopsOpening(symbol));
        return out;
    }

    /**
     * The shops the server's links file opens from npc [symbol], in its menu's order; null when the
     * server has no links file, so the page leaves the card out. Read each time: it is one small
     * file, and the Shop Manager may have just saved it.
     */
    private List<String> shopsOpening(String symbol) {
        Path file = layout == null ? null : layout.shopLinks();
        if (file == null) return null;
        List<String> out = new ArrayList<>();
        if (symbol == null) return out;
        try {
            ShopLinks links = ShopLinks.read(file);
            for (Map<String, Object> e : links.entries()) {
                if (ShopLinks.strings(e, ShopLinks.NPCS).contains(symbol))
                    out.addAll(ShopLinks.shopsOf(e));
            }
        } catch (IOException | RuntimeException e) {
            // The Shop Manager says what is wrong with the file; here it opens nothing.
        }
        return out;
    }

    private static Object orNull(Object o) {
        return o == null ? Map.of() : o;
    }

    private Map<String, Object> look(CustomNpcs.ServerDef d) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("name", d.name);
        out.put("options", java.util.Arrays.asList(d.options));
        out.put("combatLevel", d.combatLevel);
        out.put("size", d.size);
        out.put("scale", List.of(d.widthScale, d.heightScale));
        out.put("models", ints(d.models));
        out.put("chatheadModels", ints(d.chatheadModels));
        out.put("recolours", pairs(d.recolours));
        out.put("retextures", pairs(d.retextures));
        out.put("stand", d.standAnim);
        out.put("walk", d.walkAnim);
        return out;
    }

    private Map<String, Object> server(CustomNpcs.ServerDef d) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("examine", d.examine);
        out.put("stats", d.stats);
        Map<String, Object> params = new LinkedHashMap<>();
        // Each param's row: the key stays what the server reads (param.sym's name, else the
        // number), and [paramInfo]
        // adds what to call it and, for a param nobody named, which npcs carry it.
        Map<String, Object> info = new LinkedHashMap<>();
        if (paramUses == null) paramUses = ParamInfo.npcUses(game);
        for (Map.Entry<Integer, Object> e : d.params.entrySet()) {
            String key = symbols.paramNames.getOrDefault(e.getKey(), String.valueOf(e.getKey()));
            params.put(key, e.getValue());
            String name = ParamInfo.name(e.getKey(), symbols.paramNames);
            ParamInfo.Use use = paramUses.get(e.getKey());
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", e.getKey());
            m.put("label", name == null ? "Param " + e.getKey() : ParamInfo.words(name));
            m.put("uses", name != null || use == null ? null : use.describe("npcs"));
            info.put(key, m);
        }
        out.put("params", params);
        out.put("paramInfo", info);
        Map<String, Object> anims = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> e : CustomNpcs.ANIM_PARAMS.entrySet()) {
            anims.put(e.getKey(), d.params.get(e.getValue()) instanceof Integer i ? i : -1);
        }
        out.put("anims", anims);
        out.put("huntRange", d.huntRange);
        out.put("huntMode", d.huntMode);
        out.put("aggressive", d.huntRange > 0 && d.huntMode != null);
        out.put("wanderRange", d.wanderRange);
        return out;
    }

    private static List<Integer> ints(int[] a) {
        List<Integer> out = new ArrayList<>(a.length);
        for (int v : a) out.add(v);
        return out;
    }

    private static List<Object> pairs(List<int[]> pairs) {
        List<Object> out = new ArrayList<>();
        for (int[] p : pairs) out.add(List.of(p[0], p[1]));
        return out;
    }

    // --- data/combat -----------------------------------------------------------------------

    /** One of data/combat's files, parsed, read again when it changes; null when there is none. */
    private Map<String, Object> combatFile(String name) {
        Path dir = folder == null ? null : layout.combat();
        if (dir == null) return null;
        Path file = dir.resolve(name);
        try {
            if (!Files.isRegularFile(file)) return null;
            long stamp = Files.getLastModifiedTime(file).toMillis();
            Object[] cached = combatFiles.get(name);
            if (cached == null || (long) cached[0] != stamp) {
                @SuppressWarnings("unchecked")
                Map<String, Object> m =
                        (Map<String, Object>)
                                JsonText.plain(
                                        JsonText.parse(
                                                Files.readString(file, StandardCharsets.UTF_8)));
                cached = new Object[] {stamp, m};
                combatFiles.put(name, cached);
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> m = (Map<String, Object>) cached[1];
            return m;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private Object combatEntry(String file, int id) {
        Map<String, Object> m = combatFile(file);
        return m != null && m.get("npcs") instanceof Map<?, ?> npcs
                ? npcs.get(String.valueOf(id))
                : null;
    }

    private List<String> attributesOf(int id) {
        List<String> out = new ArrayList<>();
        Map<String, Object> m = combatFile("npc_attributes.json");
        if (m == null || !(m.get("attributes") instanceof Map<?, ?> kinds)) return out;
        for (Map.Entry<?, ?> e : kinds.entrySet()) {
            if (e.getValue() instanceof List<?> ids && ids.contains(id))
                out.add(String.valueOf(e.getKey()));
        }
        return out;
    }

    private List<String> attributeKinds() {
        Map<String, Object> m = combatFile("npc_attributes.json");
        List<String> out = new ArrayList<>();
        if (m != null && m.get("attributes") instanceof Map<?, ?> kinds)
            for (Object k : kinds.keySet()) out.add(String.valueOf(k));
        return out;
    }

    // --- data/drops and spawns ---------------------------------------------------------------

    private Path dropsFolder() {
        return folder == null ? null : layout.drops();
    }

    private List<Path> dropFiles(Path drops) throws IOException {
        try (Stream<Path> s = Files.walk(drops)) {
            return s.filter(p -> Files.isRegularFile(p) && p.toString().endsWith(".json"))
                    .sorted()
                    .toList();
        }
    }

    /**
     * The tables in data/drops whose {@code npcs} name [symbol] or [id], as the Drop Table Editor
     * names them.
     */
    private List<String> tablesNaming(String symbol, int id) throws IOException {
        Path drops = dropsFolder();
        if (drops == null) return List.of();
        List<Path> files = dropFiles(drops);
        long newest = 0;
        for (Path f : files) newest = Math.max(newest, Files.getLastModifiedTime(f).toMillis());
        String stamp = files.size() + "@" + newest;
        if (!stamp.equals(dropsStamp)) {
            Map<String, List<String>> index = new HashMap<>();
            for (Path f : files) {
                String name = drops.relativize(f).toString().replace('\\', '/');
                name = FileNames.without(name, FileNames.JSON);
                try {
                    JsonText.Node root =
                            JsonText.parse(Files.readString(f, StandardCharsets.UTF_8));
                    JsonText.Node npcs = root.object() == null ? null : root.object().get("npcs");
                    if (npcs == null || npcs.array() == null) continue;
                    for (JsonText.Node n : npcs.array()) {
                        Object v = JsonText.plain(n);
                        index.computeIfAbsent(String.valueOf(v), k -> new ArrayList<>()).add(name);
                    }
                } catch (RuntimeException bad) {
                    // A table the server cannot read either names no npc.
                }
            }
            tablesByNpc = index;
            dropsStamp = stamp;
        }
        List<String> out = new ArrayList<>();
        if (symbol != null) out.addAll(tablesByNpc.getOrDefault(symbol, List.of()));
        for (String t : tablesByNpc.getOrDefault(String.valueOf(id), List.of()))
            if (!out.contains(t)) out.add(t);
        return out;
    }

    /**
     * Where the server places the npc, as the World Editor shows it (ServerSpawns): the game
     * cache's spawns less removed.json's, and spawns.json's. How many, and the first few. Read
     * again when either file changes.
     */
    private Map<String, Object> spawns(int id) {
        Map<String, Object> out = new LinkedHashMap<>();
        List<Object> at = new ArrayList<>();
        List<int[]> all = spawnIndex().getOrDefault(id, List.of());
        for (int[] s : all) {
            if (at.size() < SPAWNS_SHOWN) at.add(Map.of("x", s[0], "z", s[1], "level", s[2]));
        }
        out.put("count", all.size());
        out.put("at", at);
        return out;
    }

    private Map<Integer, List<int[]>> spawnIndex() {
        Path npcs = folder == null ? null : layout.npcData();
        String stamp = "";
        try {
            for (String f : List.of("spawns.json", "removed.json")) {
                Path p = npcs == null ? null : npcs.resolve(f);
                stamp +=
                        p != null && Files.isRegularFile(p)
                                ? Files.getLastModifiedTime(p).toMillis() + "|"
                                : "-|";
            }
        } catch (IOException e) {
            stamp = "?";
        }
        if (spawnIndex != null && stamp.equals(spawnStamp)) return spawnIndex;
        Map<Integer, List<int[]>> index = new HashMap<>();
        try {
            com.ucm.packed.ServerSpawns read = com.ucm.packed.ServerSpawns.read(layout, n -> "");
            if (read != null) {
                for (com.ucm.toml.NpcSpawns.Spawn s : read.spawns().all()) {
                    index.computeIfAbsent(s.id, k -> new ArrayList<>())
                            .add(new int[] {s.x, s.y, s.z});
                }
            }
        } catch (RuntimeException e) {
            // Without the server's spawns, the npc is placed nowhere that can be shown.
        }
        spawnIndex = index;
        spawnStamp = stamp;
        return index;
    }

    /**
     * Chooses what the next save does with [table]: {@code share} adds the npc's symbol to its
     * {@code npcs}, so it drops what its game npc drops; {@code copy} makes a new table from it
     * that names only this npc; null takes the choice back. Nothing is written until the npc is
     * saved.
     */
    private void planDrops(String kind, String table) {
        if (table == null || table.isEmpty()) throw new Engine.Refused("Which drop table?");
        dropPlan.removeIf(c -> table.equals(c.get("table")));
        if (kind == null || kind.isEmpty()) return;
        if (!kind.equals("share") && !kind.equals("copy"))
            throw new Engine.Refused("Unknown drop table choice: " + kind);
        tableFile(table);
        Map<String, Object> choice = new LinkedHashMap<>();
        choice.put("kind", kind);
        choice.put("table", table);
        dropPlan.add(choice);
    }

    /**
     * Carries out one drop table choice for [symbol], adding each file's text as it was to [before]
     * (null for a file this made), so a failed save can put them all back. Returns what it did, for
     * the status line.
     */
    private String writeDrops(Map<String, Object> choice, String symbol, Map<Path, String> before)
            throws IOException {
        String table = (String) choice.get("table");
        Path file = tableFile(table);
        String text = Files.readString(file, StandardCharsets.UTF_8);
        JsonText.Node root = JsonText.parse(text);
        if ("share".equals(choice.get("kind"))) {
            JsonText.Node npcs = root.object().get("npcs");
            List<Object> list = new ArrayList<>();
            if (npcs != null && npcs.array() != null)
                for (JsonText.Node n : npcs.array()) list.add(JsonText.plain(n));
            if (list.contains(symbol)) return table + " already named it";
            list.add(symbol);
            before.putIfAbsent(file, text);
            Files.writeString(
                    file,
                    JsonText.set(text, root, "npcs", JsonText.write(list)),
                    StandardCharsets.UTF_8);
            return "shared " + table;
        }
        text = JsonText.set(text, root, "npcs", JsonText.write(List.of(symbol)));
        root = JsonText.parse(text);
        text =
                JsonText.set(
                        text,
                        root,
                        "source",
                        JsonText.quote("Copied from " + table + " in UCM's NPC Manager"));
        String base = CustomNpcs.slug(nameOf(current, fields), "_");
        base = Character.toUpperCase(base.charAt(0)) + base.substring(1);
        Path target = file.resolveSibling(base + ".json");
        for (int n = 2; Files.exists(target); n++)
            target = file.resolveSibling(base + "_" + n + ".json");
        before.put(target, null);
        Files.writeString(target, text, StandardCharsets.UTF_8);
        String name = dropsFolder().relativize(target).toString().replace('\\', '/');
        return "made " + FileNames.without(name, FileNames.JSON) + " from " + table;
    }

    private Path tableFile(String table) {
        Path drops = dropsFolder();
        if (drops == null)
            throw new Engine.Refused(
                    "The server has no drop tables folder (" + layout.where("drops") + ")");
        Path f = drops.resolve(table + ".json").normalize();
        if (!f.startsWith(drops) || !Files.isRegularFile(f))
            throw new Engine.Refused("Not a drop table: " + table);
        return f;
    }

    // --- editing -------------------------------------------------------------------------

    /**
     * One change to the open custom npc's fields:
     *
     * <ul>
     *   <li>{@code set} {key, value}: a field, removed when value is null (back to the game npc's);
     *   <li>{@code stat} {stat, value}, {@code param} {name, value}, {@code anim} {anim, value}:
     *       one entry of those maps, removed when value is null;
     *   <li>{@code drops} {kind, table}: what saving does with a drop table, see {@link
     *       #planDrops}.
     * </ul>
     */
    synchronized Map<String, Object> edit(Map<String, Object> p) throws IOException {
        need();
        if (current == null) throw new Engine.Refused("Open an npc first");
        if (!custom())
            throw new Engine.Refused(
                    "A game npc is never changed: duplicate it first, then change the copy");
        String op = Json.str(p, "op");
        Snapshot before = snapshot();
        Object value = normalise(p.get("value"));
        switch (op == null ? "" : op) {
            case "set" -> {
                String key = Json.str(p, "key");
                if ("id".equals(key))
                    throw new Engine.Refused(
                            "The id is the file's: Save as gives the npc another one");
                if (!CustomNpcs.FIELDS.contains(key))
                    throw new Engine.Refused("\"" + key + "\" is not a field customs/npcs has");
                if (value == null || "".equals(value)) {
                    if ("copyFrom".equals(key))
                        throw new Engine.Refused("A custom npc always copies a game npc");
                    fields.remove(key);
                } else {
                    fields.put(key, value);
                }
            }
            case "stat" -> entry("stats", Json.str(p, "stat"), value);
            case "param" -> entry("params", Json.str(p, "name"), value);
            case "anim" -> entry("anims", Json.str(p, "anim"), value);
            case "drops" -> planDrops(Json.str(p, "kind"), Json.str(p, "table"));
            default -> throw new Engine.Refused("Unknown edit: " + op);
        }
        if (fields.equals(before.fields()) && dropPlan.equals(before.dropPlan())) return document();
        undo.push(before);
        while (undo.size() > MAX_UNDO) undo.removeLast();
        redo.clear();
        version++;
        return document();
    }

    private void entry(String map, String key, Object value) {
        if (key == null || key.isEmpty()) throw new Engine.Refused("Which one?");
        @SuppressWarnings("unchecked")
        Map<String, Object> m =
                fields.get(map) instanceof Map<?, ?> existing
                        ? new LinkedHashMap<>((Map<String, Object>) existing)
                        : new LinkedHashMap<>();
        if (value == null || "".equals(value)) m.remove(key);
        else m.put(key, value);
        if (m.isEmpty()) fields.remove(map);
        else fields.put(map, m);
    }

    synchronized Map<String, Object> undo() throws IOException {
        if (undo.isEmpty()) return document();
        redo.push(snapshot());
        restore(undo.pop());
        version++;
        return document();
    }

    synchronized Map<String, Object> redo() throws IOException {
        if (redo.isEmpty()) return document();
        undo.push(snapshot());
        restore(redo.pop());
        version++;
        return document();
    }

    synchronized Map<String, Object> revert() throws IOException {
        if (!custom()) return document();
        if (dirty()) undo.push(snapshot());
        fields = copy(saved);
        dropPlan = new ArrayList<>();
        version++;
        return document();
    }

    // --- saving --------------------------------------------------------------------------

    /**
     * Writes the fields that changed into the npc's file, then the drop table choices into
     * data/drops, unless the npc's file changed since it was opened: then the answer says so and
     * nothing is written until the page asks again with [force]. Should any of it fail, every file
     * is put back as it was.
     */
    synchronized Map<String, Object> save(boolean force) throws IOException {
        need();
        if (current == null || !custom())
            throw new Engine.Refused("A game npc is never changed: Save as makes a custom copy");
        if (!dirty()) throw new Engine.Refused("Nothing to save");
        String problem = CustomNpcs.problem(fields, symbols, customs);
        if (problem != null) throw new Engine.Refused("The server would refuse this: " + problem);
        String symbol = fields.get("symbol") instanceof String s ? s : null;
        if (!dropPlan.isEmpty() && symbol == null) {
            throw new Engine.Refused(
                    "A drop table names an npc by its symbol: give it one under Definition");
        }
        CustomNpcs.Entry onDisk = customs.get(current);
        if (onDisk == null)
            throw new Engine.Refused(
                    "Npc " + current + " is no longer in customs/npcs: Save as writes it again");
        Map<String, Object> out = new LinkedHashMap<>();
        if (!force && !onDisk.fields.equals(saved)) {
            out.put(
                    "conflict",
                    Map.of(
                            "file",
                            onDisk.file.toString(),
                            "name",
                            onDisk.file.getFileName().toString()));
            return out;
        }
        String before = Files.readString(onDisk.file, StandardCharsets.UTF_8);
        List<String> changed = new ArrayList<>();
        for (String key : CustomNpcs.FIELDS)
            if (!Objects.equals(onDisk.fields.get(key), fields.get(key))) changed.add(key);
        Map<Path, String> tablesBefore = new LinkedHashMap<>();
        List<String> tablesDone = new ArrayList<>();
        try {
            if (!changed.isEmpty()) {
                CustomNpcs.update(onDisk.file, current, onDisk.fields, fields);
                readCustoms();
                CustomNpcs.Entry back = customs.get(current);
                if (back == null || !back.fields.equals(fields))
                    throw new Engine.Refused("The file did not read back as saved");
            }
            for (Map<String, Object> choice : dropPlan)
                tablesDone.add(writeDrops(choice, symbol, tablesBefore));
        } catch (RuntimeException | IOException e) {
            Files.writeString(onDisk.file, before, StandardCharsets.UTF_8);
            for (Map.Entry<Path, String> t : tablesBefore.entrySet()) {
                if (t.getValue() == null) Files.deleteIfExists(t.getKey());
                else Files.writeString(t.getKey(), t.getValue(), StandardCharsets.UTF_8);
            }
            dropsStamp = "";
            readCustoms();
            if (e instanceof Engine.Refused r) throw r;
            throw new Engine.Refused(
                    "Could not save: " + e.getMessage() + ". Every file is as it was.");
        }
        saved = copy(fields);
        dropPlan = new ArrayList<>();
        dropsStamp = "";
        version++;
        String file = layout.display(onDisk.file);
        List<String> written = new ArrayList<>();
        if (!changed.isEmpty()) written.add(file);
        for (Path t : tablesBefore.keySet()) written.add(layout.display(t));
        List<String> said = new ArrayList<>();
        if (!changed.isEmpty()) said.add("Saved " + String.join(", ", changed) + " into " + file);
        if (!tablesDone.isEmpty())
            said.add((said.isEmpty() ? "Drops: " : "drops: ") + String.join(", ", tablesDone));
        out.put("written", written);
        out.put("said", String.join("; ", said) + "  ·  the server reads it at its next start");
        out.put("document", document());
        return out;
    }

    // --- deleting a custom npc -----------------------------------------------------------

    /**
     * What deleting the open custom npc would do, for the page to ask with: its file (gone, or the
     * npc taken out of it), the drop tables it is taken out of (and those left naming no npc), and
     * what stops the delete (ServerRefs): a spawn, a removed.json rule or a script naming its
     * symbol stops the server at boot.
     */
    synchronized Map<String, Object> deletePlan() throws IOException {
        return deleting(false);
    }

    /**
     * Deletes the open custom npc from the server's customs/npcs, as {@link #deletePlan} said, and
     * closes it.
     */
    synchronized Map<String, Object> delete() throws IOException {
        return deleting(true);
    }

    private Map<String, Object> deleting(boolean apply) throws IOException {
        need();
        if (current == null || !custom())
            throw new Engine.Refused(
                    "Only a custom npc can be deleted: the game's npcs are never changed");
        CustomNpcs.Entry entry = customs.get(current);
        if (entry == null)
            throw new Engine.Refused("Npc " + current + " is no longer in customs/npcs");
        int id = current;
        String symbol = entry.fields.get("symbol") instanceof String s ? s : null;
        List<String> names = new ArrayList<>(List.of(String.valueOf(id)));
        if (symbol != null) names.add(symbol);
        List<String> tables = tablesNaming(symbol, id);
        List<String> emptied = new ArrayList<>();
        for (String t : tables) {
            JsonText.Node root =
                    JsonText.parse(Files.readString(tableFile(t), StandardCharsets.UTF_8));
            JsonText.Node npcs = root.object() == null ? null : root.object().get("npcs");
            boolean others = false;
            if (npcs != null && npcs.array() != null) {
                for (JsonText.Node n : npcs.array())
                    if (!names.contains(String.valueOf(JsonText.plain(n)))) others = true;
            }
            if (!others) emptied.add(t);
        }
        List<String> blockers = new ArrayList<>();
        if (symbol != null) {
            Path drops = dropsFolder();
            for (Path f : ServerRefs.naming(layout, symbol, entry.file)) {
                if (drops == null || !f.startsWith(drops)) blockers.add(layout.display(f));
            }
        }
        String text = Files.readString(entry.file, StandardCharsets.UTF_8);
        String rest = ServerRefs.withoutObject(text, id);
        String relFile = layout.display(entry.file);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        out.put("name", nameOf(id, entry.fields));
        out.put("file", relFile);
        out.put("wholeFile", rest == null);
        out.put("symbol", symbol);
        out.put("tables", tables);
        out.put("emptied", emptied);
        out.put("blockers", blockers);
        if (!apply) return out;
        if (!blockers.isEmpty()) {
            throw new Engine.Refused(
                    "Not deleted: "
                            + String.join(", ", blockers)
                            + (blockers.size() == 1 ? " names" : " name")
                            + " it, and the server stops at startup on an npc it cannot find."
                            + " Change "
                            + (blockers.size() == 1 ? "that" : "those")
                            + " first.");
        }
        Map<Path, String> before = new LinkedHashMap<>();
        try {
            before.put(entry.file, text);
            if (rest == null) Files.delete(entry.file);
            else Files.writeString(entry.file, rest, StandardCharsets.UTF_8);
            for (String t : tables) {
                Path f = tableFile(t);
                String was = Files.readString(f, StandardCharsets.UTF_8);
                before.put(f, was);
                Files.writeString(
                        f, ServerRefs.withoutNames(was, "npcs", names), StandardCharsets.UTF_8);
            }
        } catch (RuntimeException | IOException e) {
            for (Map.Entry<Path, String> b : before.entrySet())
                Files.writeString(b.getKey(), b.getValue(), StandardCharsets.UTF_8);
            dropsStamp = "";
            readCustoms();
            throw new Engine.Refused(
                    "Not deleted: " + e.getMessage() + ". Every file is as it was.");
        }
        current = null;
        saved = fields = null;
        dropPlan = new ArrayList<>();
        undo.clear();
        redo.clear();
        dropsStamp = "";
        readCustoms();
        version++;
        out.put(
                "said",
                "Deleted npc "
                        + id
                        + (rest == null ? " and " + relFile : " from " + relFile)
                        + (tables.isEmpty() ? "" : "; took it out of " + String.join(", ", tables))
                        + "  ·  the server drops it at its next start");
        return out;
    }

    synchronized Map<String, Object> nextFreeId() throws IOException {
        need();
        try {
            return Map.of(
                    "id",
                    CustomNpcs.nextFreeId(folder),
                    "first",
                    CustomNpcs.FIRST_ID,
                    "last",
                    CustomNpcs.LAST_ID);
        } catch (CustomNpcs.Refused e) {
            throw new Engine.Refused(e.getMessage());
        }
    }

    /**
     * The open npc, unsaved edits included, as a new custom npc [id], which is then opened. A game
     * npc becomes a copy of itself; a custom npc's fields are carried over, under a symbol of its
     * own.
     */
    synchronized Map<String, Object> saveAs(int id) throws IOException {
        need();
        if (current == null) throw new Engine.Refused("Open an npc first");
        if (id < CustomNpcs.FIRST_ID || id > CustomNpcs.LAST_ID) {
            throw new Engine.Refused(
                    "A new npc's id is " + CustomNpcs.FIRST_ID + " to " + CustomNpcs.LAST_ID);
        }
        if (customs.containsKey(id))
            throw new Engine.Refused("Npc " + id + " is already in customs/npcs");
        if (client.containsKey(id) && id < CustomNpcs.FIRST_ID)
            throw new Engine.Refused("Npc " + id + " is a game npc");
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("id", id);
        String name;
        if (custom()) {
            f.put("copyFrom", fields.get("copyFrom"));
            name = nameOf(current, fields);
        } else {
            String sym = symbols.npcNames.get(current);
            f.put("copyFrom", sym != null && symbols.gameNpcs.contains(sym) ? sym : current);
            name = gameNames.getOrDefault(current, "npc");
        }
        f.put("symbol", freeSymbol(name, id));
        if (custom()) {
            for (Map.Entry<String, Object> e : fields.entrySet()) {
                if (!f.containsKey(e.getKey()) && !"symbol".equals(e.getKey()))
                    f.put(e.getKey(), copy(e.getValue()));
            }
        }
        String problem = CustomNpcs.problem(f, symbols, customs);
        if (problem != null) throw new Engine.Refused("The server would refuse it: " + problem);
        Path file;
        try {
            file = CustomNpcs.create(folder, f, name);
        } catch (CustomNpcs.Refused e) {
            throw new Engine.Refused(e.getMessage());
        }
        readCustoms();
        String rel = layout.display(file);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("written", List.of(rel));
        out.put("id", id);
        out.put(
                "said",
                "Made npc "
                        + id
                        + " ("
                        + f.get("symbol")
                        + ") in "
                        + rel
                        + "  ·  the server builds it at its next start");
        out.put("document", open(id));
        return out;
    }

    /**
     * A symbol for a new npc from its name, one no npc has: {@code goblin_custom}, else with its
     * id.
     */
    private String freeSymbol(String name, int id) {
        String base = CustomNpcs.slug(name, "_");
        for (String s : List.of(base + "_custom", base + "_" + id)) {
            if (symbols.npcs.containsKey(s)) continue;
            return s;
        }
        return "npc_" + id;
    }

    /** The file as it is now, or for a game npc, what the server reads of it. */
    synchronized Map<String, Object> source() throws IOException {
        need();
        if (current == null) throw new Engine.Refused("No npc is open");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("dirty", dirty());
        CustomNpcs.Entry e = customs.get(current);
        if (e != null) {
            out.put("file", e.file.toAbsolutePath().toString());
            out.put("title", layout.display(e.file));
            out.put(
                    "lead",
                    dirty()
                            ? "The server's file as it is now. Your unsaved changes are not in it"
                                    + " yet: saving writes only the fields you changed."
                            : "The server's file as it is now. The server builds the npc from it at"
                                    + " its next start.");
            out.put("text", Files.readString(e.file, StandardCharsets.UTF_8));
            return out;
        }
        out.put("title", "Npc " + current + " in the game's caches");
        out.put(
                "lead",
                "A game npc has no file: this is what its definitions say. The server never changes"
                        + " it; Duplicate makes a custom npc in customs/npcs copying it.");
        Map<String, Object> doc = document();
        Map<String, Object> shown = new LinkedHashMap<>();
        shown.put("look", doc.get("look"));
        shown.put("server", doc.get("server"));
        out.put("text", Json.write(shown));
        return out;
    }

    // --- pictures --------------------------------------------------------------------------

    private ItemCache models() {
        return com.ucm.Caches.items(PackedView.tomlRoot().toFile());
    }

    private GroundTextures textures() {
        return GroundTextures.from(PackedView.tomlRoot().toFile());
    }

    /**
     * The look's models as one, each a fresh copy to pose; the ids not found are added to
     * [missing].
     */
    private ModelDefinition merged(List<Integer> ids, List<Integer> missing) {
        ItemCache cache = models();
        List<ModelDefinition> parts = new ArrayList<>();
        for (int mid : ids) {
            ModelDefinition m = cache == null ? null : cache.freshModel(mid);
            if (m != null) parts.add(m);
            else missing.add(mid);
        }
        return parts.isEmpty() ? null : ModelMerge.of(parts);
    }

    /**
     * The open npc as the game draws it, standing: its models merged, in the first frame of its
     * stand animation, recoloured and scaled. For modelgl.js. A model added to customs/models since
     * the server's last start is not in its cache yet, and is named in {@code missing}.
     */
    synchronized Map<String, Object> mesh() throws IOException {
        need();
        if (current == null) return null;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", current);
        out.put("version", version);
        CustomNpcs.ServerDef look;
        try {
            look = CustomNpcs.decode(clientBytes());
        } catch (CustomNpcs.Refused e) {
            out.put("none", true);
            return out;
        }
        List<Integer> missing = new ArrayList<>();
        ModelDefinition model = merged(ints(look.models), missing);
        out.put("missing", missing);
        if (model == null || model.faceCount == 0) {
            out.put("none", true);
            return out;
        }
        boolean posed =
                look.standAnim >= 0 && Poses.pose(model, PackedView.tomlRoot(), look.standAnim);
        GroundTextures textures = textures();
        Models3D.Lit lit =
                Models3D.lit(
                        model,
                        look.recolours,
                        look.retextures,
                        textures,
                        look.widthScale,
                        look.heightScale,
                        look.widthScale,
                        false);
        out.put("model", Browser.mesh(lit, textures));
        out.put("posed", posed);
        out.put("sourceColours", sourceColours(model));
        return out;
    }

    /**
     * The colours the models have before any recolour, most faces first: what a recolour can name.
     */
    private static List<Object> sourceColours(ModelDefinition model) {
        Map<Integer, Integer> counts = new HashMap<>();
        if (model.faceColors != null)
            for (short c : model.faceColors) counts.merge(Short.toUnsignedInt(c), 1, Integer::sum);
        List<Map.Entry<Integer, Integer>> sorted = new ArrayList<>(counts.entrySet());
        sorted.sort((a, b) -> b.getValue() - a.getValue());
        List<Object> out = new ArrayList<>();
        for (Map.Entry<Integer, Integer> e : sorted) out.add(List.of(e.getKey(), e.getValue()));
        return out;
    }

    /**
     * Every frame of animation [seq] on the open npc, as the turntable plays it: each frame's
     * positions and shade, in the same faces as {@link #mesh}, and how long it shows in client
     * ticks (20 ms).
     */
    synchronized Map<String, Object> anim(int seq) throws IOException {
        need();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("seq", seq);
        out.put("version", version);
        List<Object> frames = new ArrayList<>();
        out.put("frames", frames);
        if (current == null || seq < 0) return out;
        CustomNpcs.ServerDef look;
        try {
            look = CustomNpcs.decode(clientBytes());
        } catch (CustomNpcs.Refused e) {
            return out;
        }
        Path root = PackedView.tomlRoot();
        List<int[]> list = Poses.frames(root, seq);
        ModelDefinition model = merged(ints(look.models), new ArrayList<>());
        if (model == null || list.isEmpty()) return out;
        GroundTextures textures = textures();
        for (int[] f : list) {
            if (!Poses.poseFrame(model, root, f[0], f[1])) continue;
            Models3D.Lit lit =
                    Models3D.lit(
                            model,
                            look.recolours,
                            look.retextures,
                            textures,
                            look.widthScale,
                            look.heightScale,
                            look.widthScale,
                            false);
            Map<String, Object> frame = new LinkedHashMap<>();
            frame.put("positions", b64(lit.positions));
            frame.put("shade", b64(lit.shade));
            frame.put("length", Math.max(1, f[2]));
            frames.add(frame);
        }
        return out;
    }

    // --- helpers -----------------------------------------------------------------------------

    /**
     * A deep copy through JSON: maps keep their order, numbers become Integer as the files' own do.
     */
    @SuppressWarnings("unchecked")
    private static <T> T copy(T value) {
        return value == null ? null : (T) JsonText.plain(JsonText.parse(JsonText.write(value)));
    }

    /**
     * A value from the page in the files' own types: Integer for whole numbers, as {@link
     * CustomNpcs#load} reads them.
     */
    private static Object normalise(Object v) {
        return v == null ? null : JsonText.plain(JsonText.parse(Json.write(v)));
    }
}
