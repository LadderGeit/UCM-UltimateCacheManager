package com.ucm.engine;

import static com.ucm.engine.Encode.b64;
import static com.ucm.engine.Encode.png;

import com.ucm.FileNames;
import com.ucm.GameUnits;
import com.ucm.Prefs;
import com.ucm.Settings;
import com.ucm.item.ItemCache;
import com.ucm.item.ItemFields;
import com.ucm.item.ItemIcon;
import com.ucm.item.ItemRenderer;
import com.ucm.item.ItemStats;
import com.ucm.item.ItemToml;
import com.ucm.item.RsHsl;
import com.ucm.model.rl.ModelDefinition;
import com.ucm.model.rl.ModelRasteriser;
import com.ucm.toml.Layers;

import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The Item Manager, from the engine's side: one open item and everything done to it.
 *
 * <p>The rules are the Swing editor's ({@code ItemEditorPanel}), kept here in Java beside the
 * classes they depend on:
 *
 * <ul>
 *   <li>Edits land in the patch layer; the stock layer is never written, and a new patch file is
 *       the whole definition, never a diff.
 *   <li>Undo is snapshots of the patch text. The equipment bonuses live in the server's
 *       item_info.json, a different file, so they wait for Save and are not part of it - as in
 *       Swing.
 *   <li>Save refuses to overwrite a patch file that changed since the item was opened until the
 *       page has asked and been told to.
 *   <li>A copy never carries the keys that tie an item to another one.
 * </ul>
 *
 * <p>The cache here is this editor's own rather than the shared one, as the Swing panel's is: it
 * holds unsaved edits, and a shared copy would let them leak into every other editor's icons.
 *
 * <p>The model view is drawn by the page, on the graphics card. What it gets from here is {@link
 * #mesh}: the model as the client prepares it, with the lighting numbers, left unlit so the page
 * can relight it per angle.
 */
final class Items {

    static final String EDITOR_ID = "item-editor";

    /** A vertex normal as the page reads it: x, y, z and the magnitude. */
    private static final int NORMAL_FIELDS = 4;

    /** A face's texture coordinates: a u and a v at each corner. */
    private static final int FACE_UVS = GameUnits.CORNERS * GameUnits.UV;

    /** The item preview image, and the stone colour behind the model. */
    private static final int PREVIEW_WIDTH = 260,
            PREVIEW_HEIGHT = 230,
            PREVIEW_BACKGROUND = 0xFF3A2E20;

    private static final int MAX_UNDO = 100;
    private static final int OPTION_SLOTS = 7;
    private static final int MAX_RECENT = 24;

    /** Magnification for the Inventory view's large icon - the Swing panel's. */
    private static final int LARGE_SCALE = 6;

    /** Keys that tie an item to a different one, never carried into a copy. */
    private static final Set<String> LINK_KEYS =
            Set.of("noted_id", "noted_template", "placeholder_id", "placeholder_template_id");

    private static final Pattern OPTION = Pattern.compile("\"((?:[^\"\\\\]|\\\\.)*)\"");

    private File root;
    private ItemCache cache;
    private ItemIcon icons;
    private com.ucm.render.GroundTextures groundTextures;
    private List<Integer> ids = List.of();

    private volatile Map<Integer, String> names = Map.of();
    private volatile boolean indexing;
    private volatile int generation;

    /**
     * Which items carry each param (ParamInfo), for rows of params with no name; null until read.
     */
    private volatile Map<Integer, ParamInfo.Use> paramUses;

    /**
     * The server's own tradeable flags (ServerTradeable), read once per view; null until asked for.
     */
    private ServerTradeable trade;

    /**
     * Whether the open item's Tradeable is the server's (see {@link #serverTradeable}) rather than
     * the view's.
     */
    private boolean tradeFromServer;

    /** List thumbnails, drawn from what is saved, under their own lock. */
    private final Object thumbLock = new Object();

    private ItemIcon thumbs;
    private final Map<Integer, String> thumbUris = new HashMap<>();

    private ItemCache.ItemEntry current;
    private String loadedStamp = "";

    /** The open item as it was opened: what a save into customs/items measures the edit against. */
    private String openedText = "";

    private final Deque<String> undo = new ArrayDeque<>();
    private final Deque<String> redo = new ArrayDeque<>();
    private final Map<String, Integer> statEdits = new LinkedHashMap<>();

    /**
     * What the next save does with mystery box tables (the server's caskets), see {@link #planBox}.
     */
    private final List<Map<String, Object>> boxPlan = new ArrayList<>();

    private int version;

    // --- the cache --------------------------------------------------------------------

    synchronized Map<String, Object> state() {
        follow();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("hasCache", cache != null);
        out.put("root", root);
        out.put("count", ids.size());
        out.put("indexing", indexing);
        out.put("grid", Prefs.editor(EDITOR_ID).getBoolean("grid", true));
        out.put("animate", Settings.animateTextures());
        out.put("open", current == null ? null : current.id);
        out.put("dirty", dirty());
        return out;
    }

    /** Settings can move the cache at any time; this editor follows it. */
    private void follow() {
        File configured = Settings.items();
        File now = configured == null ? null : ItemCache.findTomlRoot(configured);
        if (!Objects.equals(now, root)) useRoot(now);
    }

    private void useRoot(File now) {
        root = now;
        current = null;
        undo.clear();
        redo.clear();
        statEdits.clear();
        boxPlan.clear();
        trade = null;
        ids = List.of();
        names = Map.of();
        synchronized (thumbLock) {
            thumbUris.clear();
            thumbs = null;
        }
        if (now == null) {
            cache = null;
            icons = null;
            groundTextures = null;
            return;
        }
        cache = new ItemCache(now);
        icons = new ItemIcon(cache);
        groundTextures = com.ucm.render.GroundTextures.from(now);
        ids = cache.itemIds();
        synchronized (thumbLock) {
            thumbs = new ItemIcon(new ItemCache(now));
        }
        indexNames();
        indexParams();
    }

    /**
     * The packed view was rebuilt under this editor (PackedSource): the server's cache changed, so
     * its item folder was deleted and written again. An id list read while that ran holds only the
     * items written so far, so the ids, names and thumbnails are read again. The open item and its
     * edits stay.
     */
    synchronized void viewRebuilt() {
        if (root == null) return;
        trade = null;
        cache = new ItemCache(root);
        icons = new ItemIcon(cache);
        groundTextures = com.ucm.render.GroundTextures.from(root);
        ids = cache.itemIds();
        synchronized (thumbLock) {
            thumbUris.clear();
            thumbs = new ItemIcon(new ItemCache(root));
        }
        Engine.event("items.reloaded", Map.of("count", ids.size()));
        indexNames();
        indexParams();
    }

    /**
     * Reads which items carry each param, in the background: a second or two over a whole cache,
     * too long to hold up opening an item. The page asks for the document again on {@code
     * items.params}.
     */
    private void indexParams() {
        final int gen = generation;
        paramUses = null;
        final java.nio.file.Path[] dirs = com.ucm.toml.CachePaths.from(root.toPath()).itemDirs();
        Thread t =
                new Thread(
                        () -> {
                            Map<Integer, ParamInfo.Use> found = ParamInfo.itemUses(dirs);
                            synchronized (Items.this) {
                                if (gen != generation) return;
                                paramUses = found;
                            }
                            Engine.event("items.params", Map.of());
                        },
                        "item-params");
        t.setDaemon(true);
        t.start();
    }

    /**
     * The server's param names (param.sym) when the items are its packed cache's; none for a TOML
     * cache.
     */
    private Map<Integer, String> paramSym() {
        return packed() ? ParamInfo.readSym(PackedSource.symbols()) : Map.of();
    }

    private ItemCache need() {
        follow();
        if (cache == null) throw new Engine.Refused("No cache is set - choose one in Settings");
        return cache;
    }

    /**
     * Every item id and the names known so far, as two lists in step.
     *
     * <p>Names come from the shared index, which the first time for a cache has to read every item
     * file; the list works by id until then, and {@code items.names} says when there is more to
     * show.
     */
    synchronized Map<String, Object> list() {
        need();
        Map<Integer, String> known = names;
        List<Object> nameList = new ArrayList<>(ids.size());
        for (Integer id : ids) {
            String n = known.get(id);
            nameList.add(n == null ? "" : n);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ids", ids);
        out.put("names", nameList);
        out.put("indexing", indexing);
        return out;
    }

    private void indexNames() {
        final int gen = ++generation;
        final ItemCache snapshot = cache;
        final List<Integer> all = new ArrayList<>(ids);
        final java.nio.file.Path tomlRoot = root.toPath();
        indexing = true;
        Thread t =
                new Thread(
                        () -> {
                            Map<Integer, String> found = Map.of();
                            try {
                                found =
                                        com.ucm.Caches.names(
                                                "items",
                                                tomlRoot,
                                                com.ucm.toml.CachePaths.from(tomlRoot).itemDirs(),
                                                () -> {
                                                    Map<Integer, String> read =
                                                            new LinkedHashMap<>();
                                                    for (Integer id : all) {
                                                        if (gen != generation)
                                                            return null; // a newer cache took over
                                                        try {
                                                            String n =
                                                                    snapshot.load(id)
                                                                            .getString("name");
                                                            if (n != null && !n.isEmpty())
                                                                read.put(id, n);
                                                        } catch (Exception ignored) {
                                                            // One unreadable item costs one name.
                                                        }
                                                    }
                                                    return read;
                                                },
                                                id -> {
                                                    try {
                                                        return snapshot.load(id).getString("name");
                                                    } catch (Exception e) {
                                                        return null;
                                                    }
                                                });
                            } finally {
                                synchronized (Items.this) {
                                    if (gen == generation) {
                                        names = found == null ? Map.of() : new HashMap<>(found);
                                        indexing = false;
                                    }
                                }
                                if (gen == generation)
                                    Engine.event("items.names", Map.of("count", names.size()));
                            }
                        },
                        "item-names");
        t.setDaemon(true);
        t.start();
    }

    /** A name this editor has just written, here and in the shared index. */
    private void noteName(int id, String name) {
        Map<Integer, String> copy = new HashMap<>(names);
        copy.put(id, name == null ? "" : name);
        names = copy;
        java.nio.file.Path tomlRoot = root.toPath();
        com.ucm.Caches.noteName(
                "items", tomlRoot, com.ucm.toml.CachePaths.from(tomlRoot).itemDirs(), id, name);
    }

    // --- the open item ---------------------------------------------------------------

    synchronized Map<String, Object> open(int id) throws IOException {
        ItemCache c = need();
        current = c.load(id);
        loadedStamp = stampOf(current.patchFile());
        // The view's Tradeable is the client's Grand Exchange flag, which the Mystery box lacks
        // while the server lets
        // it be traded: the item opens with the server's answer, and a change to it is measured
        // against that.
        Boolean tradeable = serverTradeable(id);
        tradeFromServer = tradeable != null;
        if (tradeable != null) current.assume("is_tradeable", tradeable ? "true" : "false");
        openedText = current.completeText();
        undo.clear();
        redo.clear();
        statEdits.clear();
        boxPlan.clear();
        version++;
        return document();
    }

    private boolean dirty() {
        return (current != null && current.isDirty()) || !statEdits.isEmpty() || !boxPlan.isEmpty();
    }

    synchronized Map<String, Object> document() {
        if (current == null) return null;
        ItemCache.ItemEntry e = current;
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("version", version);
        doc.put("id", e.id);
        String rawName = e.raw("name");
        String name = rawName == null ? null : unquote(rawName);
        doc.put("name", name == null ? "" : name);
        doc.put("dirty", dirty());
        doc.put("itemDirty", e.isDirty());
        doc.put("canUndo", !undo.isEmpty());
        doc.put("canRedo", !redo.isEmpty());
        boolean patched = cache.isPatched(e.id);
        doc.put("patched", patched);
        String stock = com.ucm.toml.Layers.stock(root.toPath());
        File shown =
                patched
                        ? e.patchFile()
                        : new File(
                                root,
                                (stock == null ? Layers.STOCK : stock) + "/item/" + e.id + ".toml");
        doc.put("file", shown.getAbsolutePath());
        doc.put("relative", relative(shown));
        doc.put("writesTo", relative(e.patchFile()));
        if (packed()) {
            // From a server's packed cache an item saves into its customs/items: in place when it
            // is a custom
            // item, else as a new custom item copying it. With no server around the cache, nowhere.
            java.nio.file.Path folder = PackedSource.customItems();
            String custom = folder == null ? null : com.ucm.packed.CustomItems.fileOf(folder, e.id);
            doc.put("packed", true);
            doc.put("readOnly", folder == null);
            doc.put(
                    "customFile",
                    custom == null ? null : PackedSource.shown(folder.resolve(custom)));
            doc.put("patched", custom != null);
            // The server's own file, not the view's copy under %LOCALAPPDATA%: that one is UCM's,
            // rebuilt on every
            // refresh, and showing it made a custom item look as though it lived somewhere else. A
            // game item has
            // no file of its own.
            doc.put(
                    "file",
                    custom != null
                            ? folder.resolve(custom).toAbsolutePath().toString()
                            : "Item "
                                    + e.id
                                    + " in the packed cache, which the server cannot change");
            doc.put(
                    "relative",
                    custom != null
                            ? PackedSource.shown(folder.resolve(custom))
                            : "game item " + e.id);
            doc.put(
                    "writesTo",
                    custom != null
                            ? PackedSource.shown(folder.resolve(custom))
                            : "a new custom item in "
                                    + (folder == null
                                            ? "customs/items"
                                            : PackedSource.shown(folder))
                                    + ", copying this one");
            doc.put("box", box(e));
        }
        doc.put("model", e.getInt("inventory_model"));
        Integer wornAt = e.getInt("wear_pos_0");
        if (wornAt == null) wornAt = e.getInt("wearpos1");
        doc.put("wearable", wornAt != null && wornAt >= 0);

        List<Object> fields = new ArrayList<>();
        for (ItemFields.Field f : ItemFields.ALL) {
            String raw = e.raw(f.key);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("key", f.key);
            m.put("label", f.label);
            m.put("group", f.group);
            m.put("kind", f.kind.name().toLowerCase());
            m.put("hint", f.hint);
            m.put("set", raw != null);
            if (f.key.equals("is_tradeable") && tradeFromServer) {
                m.put(
                        "hint",
                        "Whether players may trade it, as the server decides: the custom item's own"
                                + " \"tradeable\", else the game cache's flag and"
                                + " data/items/untradeables.json");
            }
            if (packed() && !com.ucm.packed.CustomItems.canSay(f.key)) {
                m.put(
                        "locked",
                        "The server's custom items (customs/items) have no field for "
                                + f.label
                                + ", so it cannot be changed from here: the server keeps what the"
                                + " copied item has.");
            }
            m.put(
                    "value",
                    raw == null
                            ? null
                            : f.kind == ItemFields.Kind.BOOL
                                    ? (Object) (raw.trim().equals("true") || raw.trim().equals("1"))
                                    : f.kind == ItemFields.Kind.TEXT ? unquote(raw) : raw.trim());
            fields.add(m);
        }
        doc.put("groups", ItemFields.GROUPS);
        doc.put("fields", fields);

        String paramsRaw = e.raw("params");
        if (paramsRaw == null) {
            doc.put("params", null);
        } else {
            List<Object> params = new ArrayList<>();
            Map<Integer, String> sym = paramSym();
            Map<Integer, ParamInfo.Use> uses = paramUses;
            for (Map.Entry<String, String> p : ItemFields.parseParams(paramsRaw).entrySet()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("key", p.getKey());
                m.put("raw", p.getValue());
                m.put("value", ItemFields.paramInner(p.getValue()));
                Integer pid = p.getKey().matches("\\d+") ? Integer.valueOf(p.getKey()) : null;
                String paramName = pid == null ? null : ParamInfo.name(pid, sym);
                m.put("name", paramName);
                m.put("label", paramName == null ? null : ParamInfo.words(paramName));
                ParamInfo.Use use = uses == null || pid == null ? null : uses.get(pid);
                m.put("uses", use == null ? null : use.describe("items"));
                params.add(m);
            }
            doc.put("params", params);
        }

        doc.put("options", options(e));
        List<Object> recolours = new ArrayList<>();
        for (int[] pair : e.pairs("replace_color")) recolours.add(List.of(pair[0], pair[1]));
        doc.put("recolours", recolours);

        Map<String, Object> view = new LinkedHashMap<>();
        view.put("xan2d", orZero(e.getInt("xan2d")));
        view.put("yan2d", orZero(e.getInt("yan2d")));
        view.put("zan2d", orZero(e.getInt("zan2d")));
        Integer zoom = e.getInt("zoom2d");
        view.put("zoom2d", zoom == null ? ItemRenderer.DEFAULT_ZOOM : zoom);
        view.put("xOffset2d", orZero(e.getInt("x_offset2d")));
        view.put("yOffset2d", orZero(e.getInt("y_offset2d")));
        doc.put("view", view);

        doc.put("stats", stats(e.id));
        doc.put("statsPending", statEdits.size());
        doc.put("look", look(e));
        return doc;
    }

    /**
     * Params by number, as the view writes them; a key that is no number (a hand-written file)
     * after them.
     */
    private static final java.util.Comparator<String> PARAM_ORDER =
            (a, b) -> {
                boolean na = a.matches("\\d{1,9}"), nb = b.matches("\\d{1,9}");
                return na && nb
                        ? Integer.compare(Integer.parseInt(a), Integer.parseInt(b))
                        : na != nb ? (na ? -1 : 1) : a.compareTo(b);
            };

    /** Keys that change nothing about how an item is drawn. */
    private static final Set<String> NOT_DRAWN =
            Set.of(
                    "name",
                    "interface_options",
                    "ground_options",
                    "params",
                    "cost",
                    "is_tradeable",
                    "members",
                    "stackable",
                    "examine",
                    "team",
                    "weight",
                    "category",
                    "wearpos1",
                    "wearpos2",
                    "wearpos3");

    /**
     * Everything the pictures depend on, as one string, so the page fetches a new model when it
     * changed and not when a name or an option did.
     */
    private static String look(ItemCache.ItemEntry e) {
        StringBuilder sb = new StringBuilder().append(e.id);
        for (String key : new java.util.TreeSet<>(e.keys())) {
            if (NOT_DRAWN.contains(key)) continue;
            sb.append('|').append(key).append('=').append(e.raw(key));
        }
        return Integer.toHexString(sb.toString().hashCode()) + ":" + sb.length();
    }

    private String relative(File f) {
        String abs = f.getAbsolutePath();
        String base = root.getAbsolutePath();
        return abs.startsWith(base) ? abs.substring(base.length() + 1).replace('\\', '/') : abs;
    }

    private static int orZero(Integer v) {
        return v == null ? 0 : v;
    }

    private static String unquote(String raw) {
        String v = raw.trim();
        return v.length() >= 2 && v.startsWith("\"") && v.endsWith("\"")
                ? v.substring(1, v.length() - 1).replace("\\\"", "\"")
                : v;
    }

    /** The option slots, blanks included, as the client indexes them. */
    private static List<String> options(ItemCache.ItemEntry e) {
        List<String> out = new ArrayList<>();
        String raw = e.raw("interface_options");
        if (raw != null) {
            Matcher m = OPTION.matcher(raw);
            while (m.find()) out.add(m.group(1).replace("\\\"", "\""));
        }
        while (out.size() < OPTION_SLOTS) out.add("");
        return out.subList(0, OPTION_SLOTS);
    }

    /** The worn stats, with any bonus typed but not yet saved in its place. */
    private Map<String, Object> stats(int id) {
        ItemStats all = com.ucm.Caches.itemStats(root);
        ItemStats.Stats st = all == null ? null : all.of(id);
        if (st == null) return null;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("slot", ItemStats.slotName(st.slot) + (st.twoHanded ? ", two-handed" : ""));
        out.put(
                "type",
                st.weaponType == null || st.weaponType.isEmpty()
                        ? null
                        : st.weaponType.toLowerCase().replace('_', ' '));
        out.put(
                "weight",
                st.weight == null
                        ? null
                        : st.weight == Math.rint(st.weight)
                                ? String.valueOf(st.weight.longValue())
                                : String.valueOf(st.weight));
        List<Object> rows = new ArrayList<>();
        for (ItemStats.Stat s : ItemStats.rowsFor(st)) {
            Integer onFile = st.value(s.key);
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("group", s.group);
            r.put("key", s.key);
            r.put("label", s.label);
            r.put("set", onFile != null);
            r.put("value", statEdits.containsKey(s.key) ? statEdits.get(s.key) : onFile);
            r.put("pending", statEdits.containsKey(s.key));
            rows.add(r);
        }
        out.put("groups", ItemStats.GROUPS);
        out.put("rows", rows);
        File file = ItemStats.fileFor(root);
        out.put("file", file == null ? null : file.getName());
        return out;
    }

    // --- mystery boxes ---------------------------------------------------------------

    /*
     * The server opens a mystery box by a table in data/drops/caskets that names the box's symbol in its "items"
     * list, as a monster's table names its npcs. A custom item gets a Drops card here as an
     * npc does in the NPC Manager: the tables that open it, or the choice to share a box's table or start a new one from
     * it, written on Save. The clue tiers' and impling jars' tables have no "items" and are not offered: the wiki tools
     * write the clue tiers again, which would take a box's name out.
     */

    /** The server's data/drops/caskets, beside its customs/items; null when there is none. */
    private static Path casketsFolder() {
        return PackedSource.customItems() == null ? null : PackedSource.layout().caskets();
    }

    /**
     * Each casket table that names box items ("caskets/mystery_box"), with the symbols it names, by
     * file name.
     */
    private static Map<String, List<String>> boxTables(Path caskets) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        List<Path> files;
        try (java.util.stream.Stream<Path> s = Files.list(caskets)) {
            files = s.filter(f -> f.toString().endsWith(".json")).sorted().toList();
        } catch (IOException e) {
            return out;
        }
        for (Path f : files) {
            try {
                com.ucm.packed.JsonText.Node root =
                        com.ucm.packed.JsonText.parse(Files.readString(f, StandardCharsets.UTF_8));
                com.ucm.packed.JsonText.Node items =
                        root.object() == null ? null : root.object().get("items");
                if (items == null || items.array() == null) continue;
                List<String> names = new ArrayList<>();
                for (com.ucm.packed.JsonText.Node n : items.array())
                    names.add(String.valueOf(com.ucm.packed.JsonText.plain(n)));
                String name = f.getFileName().toString();
                out.put("caskets/" + FileNames.without(name, FileNames.JSON), names);
            } catch (IOException | RuntimeException bad) {
                // A table the server cannot read opens no box; the server names it at startup.
            }
        }
        return out;
    }

    /**
     * The open item's Drops card, for a custom item of a server that has casket tables; null
     * otherwise.
     */
    private Map<String, Object> box(ItemCache.ItemEntry e) {
        Path folder = PackedSource.customItems();
        Path caskets = casketsFolder();
        if (folder == null
                || caskets == null
                || com.ucm.packed.CustomItems.fileFor(folder, e.id) == null) return null;
        String symbol = com.ucm.packed.CustomItems.symbolOf(folder, e.id);
        Map<String, List<String>> tables = boxTables(caskets);
        List<String> opens = new ArrayList<>();
        if (symbol != null)
            for (Map.Entry<String, List<String>> t : tables.entrySet())
                if (t.getValue().contains(symbol)) opens.add(t.getKey());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("symbol", symbol);
        String suggested = null;
        if (symbol == null) {
            try {
                suggested =
                        com.ucm.packed.CustomItems.freeSymbol(
                                folder, PackedSource.symbols(), e.getString("name"));
            } catch (IOException | RuntimeException ex) {
                // Without the names, saving says why.
            }
        }
        out.put("suggested", suggested);
        out.put("tables", opens);
        out.put("offered", tables.keySet().stream().filter(t -> !opens.contains(t)).toList());
        out.put("plan", new ArrayList<>(boxPlan));
        return out;
    }

    /**
     * Chooses what the next save does with box table [table]: {@code share} adds the item's symbol
     * to its {@code items}, so the item opens it too; {@code copy} makes a new table from it that
     * only this item opens; null takes the choice back. Not in the undo history, as bonuses are
     * not: it is the server's drop tables, not the item, and waits for Save.
     */
    private void planBox(String kind, String table) {
        if (table == null || table.isEmpty()) throw new Engine.Refused("Which drop table?");
        boxPlan.removeIf(c -> table.equals(c.get("table")));
        if (kind == null || kind.isEmpty()) return;
        if (!kind.equals("share") && !kind.equals("copy"))
            throw new Engine.Refused("Unknown drop table choice: " + kind);
        Path folder = PackedSource.customItems();
        Path caskets = casketsFolder();
        if (!packed()
                || folder == null
                || com.ucm.packed.CustomItems.fileFor(folder, current.id) == null) {
            throw new Engine.Refused(
                    "Only a custom item opens a drop table: save it as a custom item first");
        }
        if (caskets == null || !boxTables(caskets).containsKey(table))
            throw new Engine.Refused("Not a mystery box table: " + table);
        Map<String, Object> choice = new LinkedHashMap<>();
        choice.put("kind", kind);
        choice.put("table", table);
        boxPlan.add(choice);
    }

    /**
     * Carries out one box table choice for [symbol], adding each file's text as it was to [before]
     * (null for a file this made), so a failed save can put them all back. Returns what it did, for
     * the status line.
     */
    private static String writeBox(
            Map<String, Object> choice, String symbol, Map<Path, String> before)
            throws IOException {
        Path caskets = casketsFolder();
        String table = (String) choice.get("table");
        Path file = caskets.resolve(table.substring(table.indexOf('/') + 1) + ".json").normalize();
        if (!file.startsWith(caskets) || !Files.isRegularFile(file))
            throw new Engine.Refused("Not a drop table: " + table);
        String text = Files.readString(file, StandardCharsets.UTF_8);
        com.ucm.packed.JsonText.Node root = com.ucm.packed.JsonText.parse(text);
        if ("share".equals(choice.get("kind"))) {
            List<Object> list = new ArrayList<>();
            com.ucm.packed.JsonText.Node items = root.object().get("items");
            if (items != null && items.array() != null)
                for (com.ucm.packed.JsonText.Node n : items.array())
                    list.add(com.ucm.packed.JsonText.plain(n));
            if (list.contains(symbol)) return table + " already opened it";
            list.add(symbol);
            before.putIfAbsent(file, text);
            Files.writeString(
                    file,
                    com.ucm.packed.JsonText.set(
                            text, root, "items", com.ucm.packed.JsonText.write(list)),
                    StandardCharsets.UTF_8);
            return "shared " + table;
        }
        text =
                com.ucm.packed.JsonText.set(
                        text, root, "items", com.ucm.packed.JsonText.write(List.of(symbol)));
        root = com.ucm.packed.JsonText.parse(text);
        text =
                com.ucm.packed.JsonText.set(
                        text,
                        root,
                        "source",
                        com.ucm.packed.JsonText.quote(
                                "Copied from " + table + " in UCM's Item Manager"));
        Path target = caskets.resolve(symbol + ".json");
        for (int n = 2; Files.exists(target); n++)
            target = caskets.resolve(symbol + "_" + n + ".json");
        before.put(target, null);
        Files.writeString(target, text, StandardCharsets.UTF_8);
        String name = target.getFileName().toString();
        return "made caskets/" + FileNames.without(name, FileNames.JSON) + " from " + table;
    }

    // --- deleting a custom item ------------------------------------------------------

    /**
     * What deleting the open custom item would do, for the page to ask with: its file (gone, or the
     * item taken out of it), the box tables it is taken out of, the drop tables that still drop it
     * (the server skips those entries), and what stops the delete (ServerRefs).
     */
    synchronized Map<String, Object> deletePlan() throws IOException {
        return deleting(false);
    }

    /**
     * Deletes the open custom item from the server's customs/items, as {@link #deletePlan} said,
     * and closes it.
     */
    synchronized Map<String, Object> delete() throws IOException {
        return deleting(true);
    }

    private Map<String, Object> deleting(boolean apply) throws IOException {
        if (current == null) throw new Engine.Refused("No item is open");
        Path folder = PackedSource.customItems();
        Path file =
                folder == null || !packed()
                        ? null
                        : com.ucm.packed.CustomItems.fileFor(folder, current.id);
        if (file == null)
            throw new Engine.Refused(
                    "Only a server's custom item can be deleted: item "
                            + current.id
                            + " is the game's");
        int id = current.id;
        com.ucm.packed.ServerLayout layout = PackedSource.layout();
        Path dropsDir = layout.drops();
        String symbol = com.ucm.packed.CustomItems.symbolOf(folder, id);
        Path caskets = casketsFolder();
        Map<String, List<String>> tables = caskets == null ? Map.of() : boxTables(caskets);
        List<String> boxes = new ArrayList<>();
        List<String> drops = new ArrayList<>();
        List<String> blockers = new ArrayList<>();
        if (symbol != null) {
            for (Path f : ServerRefs.naming(layout, symbol, file)) {
                String rel =
                        dropsDir != null && f.startsWith(dropsDir) && f.toString().endsWith(".json")
                                ? dropsDir.relativize(f).toString().replace('\\', '/')
                                : null;
                String table =
                        rel == null ? null : rel.substring(0, rel.length() - ".json".length());
                if (table != null && tables.getOrDefault(table, List.of()).contains(symbol))
                    boxes.add(table);
                else if (table != null) drops.add(table);
                else blockers.add(layout.display(f));
            }
        }
        for (int copy : com.ucm.packed.CustomItems.copying(folder, id))
            blockers.add("custom item " + copy + ", which copies it");
        String text = Files.readString(file, StandardCharsets.UTF_8);
        String rest = ServerRefs.withoutObject(text, id);
        String relFile = layout.display(file);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        out.put("name", current.getString("name"));
        out.put("file", relFile);
        out.put("wholeFile", rest == null);
        out.put("symbol", symbol);
        out.put("boxes", boxes);
        out.put("drops", drops);
        out.put("blockers", blockers);
        if (!apply) return out;
        if (!blockers.isEmpty()) {
            throw new Engine.Refused(
                    "Not deleted: "
                            + String.join(", ", blockers)
                            + (blockers.size() == 1 ? " names" : " name")
                            + " it, and the server stops at startup on an item it cannot find."
                            + " Change "
                            + (blockers.size() == 1 ? "that" : "those")
                            + " first.");
        }
        Map<Path, String> before = new LinkedHashMap<>();
        try {
            before.put(file, text);
            if (rest == null) Files.delete(file);
            else Files.writeString(file, rest, StandardCharsets.UTF_8);
            for (String table : boxes) {
                Path t = caskets.resolve(table.substring(table.indexOf('/') + 1) + ".json");
                String was = Files.readString(t, StandardCharsets.UTF_8);
                before.put(t, was);
                Files.writeString(
                        t,
                        ServerRefs.withoutNames(was, "items", List.of(symbol)),
                        StandardCharsets.UTF_8);
            }
        } catch (RuntimeException | IOException e) {
            restore(before);
            throw new Engine.Refused(
                    "Not deleted: " + e.getMessage() + ". Every file is as it was.");
        }
        // The view's copy goes too: the server's cache keeps the item until its next start, and the
        // list should not.
        String stock = com.ucm.toml.Layers.stock(root.toPath());
        Files.deleteIfExists(
                new File(root, (stock == null ? Layers.STOCK : stock) + "/item/" + id + ".toml")
                        .toPath());
        com.ucm.toml.Layers.forget();
        ids = cache.itemIds();
        forgetThumb(id);
        current = null;
        undo.clear();
        redo.clear();
        statEdits.clear();
        boxPlan.clear();
        version++;
        out.put(
                "said",
                "Deleted item "
                        + id
                        + (rest == null ? " and " + relFile : " from " + relFile)
                        + (boxes.isEmpty() ? "" : "; no box table opens it now")
                        + "  ·  the server drops it at its next start");
        return out;
    }

    /**
     * Puts back each file in [before] as it was: its text, or gone when it was null (a file the
     * failed write made).
     */
    private static void restore(Map<Path, String> before) throws IOException {
        for (Map.Entry<Path, String> t : before.entrySet()) {
            if (t.getValue() == null) Files.deleteIfExists(t.getKey());
            else Files.writeString(t.getKey(), t.getValue(), StandardCharsets.UTF_8);
        }
    }

    // --- edits -----------------------------------------------------------------------

    @SuppressWarnings("unchecked")
    synchronized Map<String, Object> edit(Map<String, Object> p) {
        if (current == null) throw new Engine.Refused("No item is open");
        Object v = p.get("version");
        if (!(v instanceof Number n) || n.intValue() != version) {
            throw new Engine.Refused("The item changed underneath that edit - try again");
        }
        String op = Json.str(p, "op");
        ItemCache.ItemEntry e = current;
        switch (op == null ? "" : op) {
            case "set" -> {
                ItemFields.Field f = ItemFields.byKey(Json.str(p, "key"));
                if (f == null) throw new Engine.Refused("Not a field this editor sets");
                Object value = p.get("value");
                String raw =
                        switch (f.kind) {
                            case BOOL -> Boolean.TRUE.equals(value) ? "true" : "false";
                            case TEXT -> "\"" + String.valueOf(value).replace("\"", "\\\"") + "\"";
                            case INT -> {
                                String s = String.valueOf(value).trim();
                                if (!s.matches("-?\\d+"))
                                    throw new Engine.Refused(f.label + " takes a whole number");
                                yield s;
                            }
                        };
                if (raw.equals(e.raw(f.key))) return document();
                pushUndo();
                e.set(f.key, raw);
            }
            case "setDefault" -> {
                ItemFields.Field f = ItemFields.byKey(Json.str(p, "key"));
                if (f == null) throw new Engine.Refused("Not a field this editor sets");
                pushUndo();
                e.set(f.key, ItemFields.defaultRaw(f));
            }
            case "addParams" -> {
                pushUndo();
                e.set("params", "{ }");
            }
            case "addParam" -> {
                String key = Json.str(p, "key");
                if (key != null && !key.trim().matches("\\d+")) {
                    // A name, as the rows show them: the server's param.sym says its number.
                    for (Map.Entry<Integer, String> s : paramSym().entrySet()) {
                        if (s.getValue().equalsIgnoreCase(key.trim()))
                            key = String.valueOf(s.getKey());
                    }
                }
                if (key == null || !key.trim().matches("\\d+"))
                    throw new Engine.Refused(
                            "A param is a number, or a name in the server's param.sym");
                Map<String, String> params = ItemFields.parseParams(e.raw("params"));
                if (params.containsKey(key.trim()))
                    throw new Engine.Refused("Param " + key.trim() + " is already there");
                pushUndo();
                params.put(key.trim(), "int(0)");
                e.set("params", ItemFields.formatParams(params));
            }
            case "setParam" -> {
                String key = Json.str(p, "key");
                Map<String, String> params = ItemFields.parseParams(e.raw("params"));
                String was = params.get(key);
                if (was == null) throw new Engine.Refused("No param " + key);
                String now = ItemFields.paramRewrap(was, String.valueOf(p.get("value")).trim());
                if (now.equals(was)) return document();
                pushUndo();
                params.put(key, now);
                e.set("params", ItemFields.formatParams(params));
            }
            case "params" -> {
                // Params by number, as the Combat stats, Requirements and Worn options cards edit
                // them: each one added
                // when missing and taken out when emptied, all in one undo step (a requirement is a
                // skill and a level).
                Map<String, Object> values = Json.obj(p, "values");
                List<Object> text = Json.list(p, "text");
                if (values == null || values.isEmpty())
                    throw new Engine.Refused("No params to set");
                Map<String, String> params = ItemFields.parseParams(e.raw("params"));
                Map<String, String> next = new java.util.TreeMap<>(PARAM_ORDER);
                next.putAll(params);
                for (Map.Entry<String, Object> given : values.entrySet()) {
                    String key = given.getKey();
                    if (!key.matches("\\d+")) throw new Engine.Refused("A param is a number");
                    String value =
                            given.getValue() == null ? "" : String.valueOf(given.getValue()).trim();
                    boolean isText = text != null && text.contains(key);
                    if (value.isEmpty()) {
                        next.remove(key);
                        continue;
                    }
                    if (!isText && !value.matches("-?\\d+"))
                        throw new Engine.Refused("Param " + key + " takes a whole number");
                    String was = params.get(key);
                    next.put(
                            key,
                            was != null
                                    ? ItemFields.paramRewrap(was, value)
                                    : '"'
                                            + (isText
                                                    ? "str("
                                                            + value.replace("\\", "\\\\")
                                                                    .replace("\"", "\\\"")
                                                            + ")"
                                                    : "int(" + value + ")")
                                            + '"');
                }
                if (new ArrayList<>(next.entrySet()).equals(new ArrayList<>(params.entrySet())))
                    return document();
                pushUndo();
                e.set("params", ItemFields.formatParams(next));
            }
            case "removeParam" -> {
                String key = Json.str(p, "key");
                Map<String, String> params = ItemFields.parseParams(e.raw("params"));
                if (params.remove(key) == null) return document();
                pushUndo();
                e.set("params", ItemFields.formatParams(params));
            }
            case "options" -> {
                List<Object> values = Json.list(p, "values");
                if (values == null || values.size() != OPTION_SLOTS)
                    throw new Engine.Refused("Seven option slots expected");
                if (values.stream().map(String::valueOf).toList().equals(options(e)))
                    return document();
                pushUndo();
                // The dumper's multi-line style, so the diff stays small.
                StringBuilder sb = new StringBuilder("[\n");
                for (Object o : values)
                    sb.append("\t\"")
                            .append(String.valueOf(o).replace("\"", "\\\""))
                            .append("\",\n");
                sb.append("]");
                e.set("interface_options", sb.toString());
            }
            case "addRecolour" -> {
                int from = ((Number) p.get("from")).intValue() & RsHsl.MASK;
                List<int[]> pairs = e.pairs("replace_color");
                for (int[] pair : pairs) {
                    if (pair[0] == from)
                        throw new Engine.Refused("That colour already has a recolour");
                }
                pushUndo();
                pairs.add(new int[] {from, from});
                e.setPairs("replace_color", pairs);
            }
            case "recolour" -> {
                int index = ((Number) p.get("index")).intValue();
                int to = ((Number) p.get("to")).intValue() & RsHsl.MASK;
                List<int[]> pairs = e.pairs("replace_color");
                if (index < 0 || index >= pairs.size())
                    throw new Engine.Refused("No such recolour");
                if (pairs.get(index)[1] == to) return document();
                pushUndo();
                pairs.get(index)[1] = to;
                e.setPairs("replace_color", pairs);
                rememberColour(to);
            }
            case "setRecolours" -> {
                // Every recolour at once, as one undo step: what the colour family shift writes.
                List<Object> given = Json.list(p, "pairs");
                if (given == null) throw new Engine.Refused("No recolours given");
                List<int[]> pairs = new ArrayList<>();
                java.util.Set<Integer> froms = new java.util.HashSet<>();
                for (Object o : given) {
                    if (!(o instanceof List<?> pair)
                            || pair.size() != 2
                            || !(pair.get(0) instanceof Number a)
                            || !(pair.get(1) instanceof Number b)) {
                        throw new Engine.Refused("A recolour is a pair of colours");
                    }
                    int from = a.intValue() & RsHsl.MASK;
                    if (!froms.add(from))
                        throw new Engine.Refused("Colour " + from + " is recoloured twice");
                    pairs.add(new int[] {from, b.intValue() & RsHsl.MASK});
                }
                List<int[]> now = e.pairs("replace_color");
                boolean same = now.size() == pairs.size();
                for (int i = 0; same && i < now.size(); i++)
                    same = java.util.Arrays.equals(now.get(i), pairs.get(i));
                if (same) return document();
                pushUndo();
                e.setPairs("replace_color", pairs);
            }
            case "removeRecolour" -> {
                int index = ((Number) p.get("index")).intValue();
                List<int[]> pairs = e.pairs("replace_color");
                if (index < 0 || index >= pairs.size())
                    throw new Engine.Refused("No such recolour");
                pushUndo();
                pairs.remove(index);
                e.setPairs("replace_color", pairs);
            }
            case "stat" -> {
                // Not in the undo history, which is the item file's: this is the
                // server's item_info.json, and it waits for Save.
                String key = Json.str(p, "key");
                ItemStats all = com.ucm.Caches.itemStats(root);
                ItemStats.Stats st = all == null ? null : all.of(e.id);
                if (st == null) throw new Engine.Refused("This item has no equipment stats");
                Object value = p.get("value");
                int parsed;
                if (value == null || String.valueOf(value).isBlank()) {
                    parsed = 0; // blank is the zero, as in the file
                } else {
                    try {
                        parsed = Integer.parseInt(String.valueOf(value).trim());
                    } catch (NumberFormatException ex) {
                        throw new Engine.Refused("A bonus is a whole number");
                    }
                }
                Integer was = st.value(key);
                if (parsed == (was == null ? 0 : was)) statEdits.remove(key);
                else statEdits.put(key, parsed);
            }
            case "box" -> planBox(Json.str(p, "kind"), Json.str(p, "table"));
            default -> throw new Engine.Refused("Unknown edit: " + op);
        }
        version++;
        return document();
    }

    private void pushUndo() {
        undo.push(current.patchText());
        while (undo.size() > MAX_UNDO) undo.removeLast();
        redo.clear();
    }

    synchronized Map<String, Object> undo() {
        if (current == null || undo.isEmpty()) return document();
        redo.push(current.patchText());
        current.revert(undo.pop());
        version++;
        return document();
    }

    synchronized Map<String, Object> redo() {
        if (current == null || redo.isEmpty()) return document();
        undo.push(current.patchText());
        current.revert(redo.pop());
        version++;
        return document();
    }

    /** Drops unsaved work by reading the item again. */
    synchronized Map<String, Object> revert() throws IOException {
        if (current == null) return null;
        return open(current.id);
    }

    // --- saving ------------------------------------------------------------------------

    /**
     * Writes the item, and any bonuses, unless the patch file changed since the item was opened -
     * then the answer says so and nothing is written until the page asks again with {@code force}.
     */
    synchronized Map<String, Object> save(boolean force) throws IOException {
        if (current == null) throw new Engine.Refused("No item is open");
        if (packed()) return savePacked(null);
        File target = current.patchFile();
        Map<String, Object> out = new LinkedHashMap<>();
        if (!force && !stampOf(target).equals(loadedStamp)) {
            out.put(
                    "conflict",
                    Map.of(
                            "file", target.getAbsolutePath(),
                            "name", target.getName(),
                            "created", loadedStamp.isEmpty()));
            return out;
        }
        List<String> written = new ArrayList<>();
        if (current.isDirty()) {
            current.save();
            written.add(target.getName());
        }
        int stats = statEdits.size();
        if (stats > 0) {
            File file = ItemStats.fileFor(root);
            if (!ItemStats.write(file, current.id, statEdits)) {
                throw new Engine.Refused(
                        "Could not write " + (file == null ? "item_info.json" : file.getName()));
            }
            statEdits.clear();
            com.ucm.Caches.forgetItemStats(root);
            written.add(stats + (stats == 1 ? " stat to " : " stats to ") + file.getName());
        }
        loadedStamp = stampOf(target);
        noteName(current.id, current.getString("name"));
        icons.invalidate(current.id);
        forgetThumb(current.id);
        ids = cache.itemIds();
        version++;
        out.put("written", written);
        out.put("document", document());
        return out;
    }

    /**
     * First id above the highest in use, free in every layer; from a packed cache, the next custom
     * item id.
     */
    synchronized Map<String, Object> nextFreeId() throws IOException {
        ItemCache c = need();
        if (packed()) {
            java.nio.file.Path folder = needCustomItems();
            try (com.ucm.cache.Js5Cache game = com.ucm.cache.Js5Cache.open(PackedSource.source())) {
                return Map.of(
                        "id",
                        com.ucm.packed.CustomItems.nextFreeId(
                                folder, PackedSource.symbols(), gameOf(game)));
            }
        }
        return Map.of("id", nextFree(c));
    }

    // --- saving into a server's customs/items ---------------------------------------------

    /** Whether the items are a packed cache's view, which is never written to (PackedSource). */
    /**
     * Whether the server lets item [id] be traded (ServerTradeable, CustomItems.serverTradeable);
     * null for a TOML cache, a packed cache with no server around it, or a server with no game
     * cache.
     */
    private Boolean serverTradeable(int id) {
        if (!packed()) return null;
        java.nio.file.Path folder = PackedSource.customItems();
        if (folder == null) return null;
        try {
            if (trade == null) trade = ServerTradeable.read(PackedSource.layout());
            if (trade == null) return null;
            final ServerTradeable t = trade;
            return com.ucm.packed.CustomItems.serverTradeable(
                    folder, PackedSource.symbols(), id, t::of);
        } catch (IOException | RuntimeException unreadable) {
            return null;
        }
    }

    private boolean packed() {
        return root != null && PackedSource.inView(root.toPath());
    }

    private static java.nio.file.Path needCustomItems() {
        java.nio.file.Path folder = PackedSource.customItems();
        if (folder == null) throw new Engine.Refused(PackedSource.READ_ONLY);
        return folder;
    }

    /**
     * The server's client cache as custom items need it: the items they copy, the models they use.
     */
    private static com.ucm.packed.CustomItems.Game gameOf(com.ucm.cache.Js5Cache cache)
            throws IOException {
        Map<Integer, byte[]> items =
                cache.files(com.ucm.cache.CacheIndex.CONFIG, com.ucm.cache.CacheIndex.Config.ITEMS);
        java.nio.file.Path models = PackedSource.customModels();
        return new com.ucm.packed.CustomItems.Game() {
            @Override
            public byte[] item(int id) {
                return items == null ? null : items.get(id);
            }

            @Override
            public boolean hasModel(int id) throws IOException {
                if (cache.table(com.ucm.cache.CacheIndex.MODELS).groups.containsKey(id))
                    return true;
                // A model added to customs/models since the server last started is not in its cache
                // yet.
                if (models == null || !Files.isDirectory(models)) return false;
                try (java.util.stream.Stream<java.nio.file.Path> s = Files.list(models)) {
                    return s.anyMatch(p -> p.getFileName().toString().startsWith(id + " "));
                }
            }
        };
    }

    /**
     * Saves the open item into the server's customs/items ({@link com.ucm.packed.CustomItems}): a
     * custom item in place, a game item (or any item, given [newId]) as a new custom item. The
     * view's copy is written as the server will build it, so the editor shows it before the
     * server's next start, and the saved item is opened.
     */
    private Map<String, Object> savePacked(Integer newId) throws IOException {
        java.nio.file.Path folder = needCustomItems();
        if (!statEdits.isEmpty()) {
            throw new Engine.Refused(
                    "Equipment stats are params in this cache: change them under Params, then"
                            + " save.");
        }
        if (newId != null && !boxPlan.isEmpty()) {
            throw new Engine.Refused(
                    "Save the drop table choice into this item first, or take it back, then save a"
                            + " new item");
        }
        if (newId == null && !current.isDirty() && boxPlan.isEmpty())
            throw new Engine.Refused("Nothing to save");
        // The drop tables first, then the item: should the item not save, the tables (and a symbol
        // given for them) are
        // put back, so a save is all or nothing, as the NPC Manager's is.
        Map<Path, String> before = new LinkedHashMap<>();
        List<String> boxDone = new ArrayList<>();
        String symbolGiven = null;
        com.ucm.packed.CustomItems.Result r = null;
        try {
            if (!boxPlan.isEmpty()) {
                String symbol = com.ucm.packed.CustomItems.symbolOf(folder, current.id);
                if (symbol == null) {
                    // A table names its box by symbol, and this item has none: it gets one from its
                    // name.
                    symbol =
                            com.ucm.packed.CustomItems.freeSymbol(
                                    folder, PackedSource.symbols(), current.getString("name"));
                    Path file = com.ucm.packed.CustomItems.fileFor(folder, current.id);
                    String text = Files.readString(file, StandardCharsets.UTF_8);
                    before.put(file, text);
                    Files.writeString(
                            file,
                            com.ucm.packed.CustomItems.withSymbol(text, current.id, symbol),
                            StandardCharsets.UTF_8);
                    if (!symbol.equals(com.ucm.packed.CustomItems.symbolOf(folder, current.id))) {
                        throw new Engine.Refused("The item's symbol did not read back as written");
                    }
                    symbolGiven = symbol;
                }
                for (Map<String, Object> choice : boxPlan)
                    boxDone.add(writeBox(choice, symbol, before));
            }
            if (newId != null || current.isDirty()) {
                try (com.ucm.cache.Js5Cache game =
                        com.ucm.cache.Js5Cache.open(PackedSource.source())) {
                    r =
                            com.ucm.packed.CustomItems.save(
                                    folder,
                                    PackedSource.symbols(),
                                    gameOf(game),
                                    current.id,
                                    openedText,
                                    current.completeText(),
                                    newId);
                }
            }
        } catch (RuntimeException | IOException e) {
            for (Map.Entry<Path, String> t : before.entrySet()) {
                if (t.getValue() == null) Files.deleteIfExists(t.getKey());
                else Files.writeString(t.getKey(), t.getValue(), StandardCharsets.UTF_8);
            }
            boolean said =
                    e instanceof Engine.Refused || e instanceof com.ucm.packed.CustomItems.Refused;
            String why =
                    (said ? "" : "Could not save: ")
                            + e.getMessage()
                            + (before.isEmpty() ? "" : ". Every file is as it was.");
            throw new Engine.Refused(why);
        }
        boxPlan.clear();
        if (r == null) {
            // Only drop tables changed: the item, and so the view's copy of it, is as it was.
            List<String> written = new ArrayList<>();
            for (Path p : before.keySet()) written.add(p.getFileName().toString());
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("written", written);
            out.put("id", current.id);
            out.put("created", false);
            out.put(
                    "said",
                    (symbolGiven != null
                                    ? "Gave it the symbol " + symbolGiven + "; drops: "
                                    : "Drops: ")
                            + String.join(", ", boxDone)
                            + "  ·  the server reads it at its next start");
            out.put("document", open(current.id));
            return out;
        }
        String stock = com.ucm.toml.Layers.stock(root.toPath());
        File view =
                new File(root, (stock == null ? Layers.STOCK : stock) + "/item/" + r.id + ".toml");
        Files.writeString(view.toPath(), r.toml, StandardCharsets.UTF_8);
        com.ucm.toml.Layers.forget();
        ids = cache.itemIds();
        String name = com.ucm.item.ItemToml.parse(r.toml).getString("name");
        noteName(r.id, name);
        icons.invalidate(r.id);
        forgetThumb(r.id);
        Map<String, Object> out = new LinkedHashMap<>();
        String written = PackedSource.shown(folder.resolve(r.file));
        out.put("written", List.of(written));
        out.put("id", r.id);
        out.put("created", r.created);
        out.put(
                "said",
                (r.created
                                ? "Made custom item " + r.id + " in " + written
                                : "Saved " + String.join(", ", r.fields) + " into " + written)
                        + (symbolGiven != null ? "; gave it the symbol " + symbolGiven : "")
                        + (boxDone.isEmpty() ? "" : "; drops: " + String.join(", ", boxDone))
                        + "  ·  the server builds it at its next start");
        out.put("document", open(r.id));
        return out;
    }

    private int nextFree(ItemCache c) {
        int id = ids.isEmpty() ? 1 : ids.get(ids.size() - 1) + 1;
        while (existsAnywhere(c, id)) id++;
        return id;
    }

    private boolean existsAnywhere(ItemCache c, int id) {
        for (String layer : c.layers()) {
            if (new File(root, layer + "/item/" + id + ".toml").isFile()) return true;
        }
        return false;
    }

    private File patchFileFor(int id) {
        return new File(root, com.ucm.toml.Layers.patchTarget(root) + "/item/" + id + ".toml");
    }

    /**
     * The open item written under another id, as a whole definition. Refused with {@code exists}
     * when that file is there and {@code overwrite} was not given, so the page can ask first.
     */
    synchronized Map<String, Object> saveAs(int id, boolean overwrite) throws IOException {
        if (current == null) throw new Engine.Refused("Open an item first");
        if (packed()) return savePacked(id);
        File target = patchFileFor(id);
        if (target.isFile() && !overwrite) {
            return Map.of(
                    "exists", Map.of("file", target.getAbsolutePath(), "bytes", target.length()));
        }
        File dir = target.getParentFile();
        if (!dir.isDirectory() && !dir.mkdirs())
            throw new Engine.Refused("Could not create " + dir);
        ItemToml copy = ItemToml.parse(current.completeText());
        copy.setRaw("id", String.valueOf(id));
        if (id != current.id) {
            for (String key : LINK_KEYS) copy.removeKey(key);
        }
        Files.write(target.toPath(), copy.serialize().getBytes(StandardCharsets.UTF_8));
        com.ucm.toml.Layers.forget();
        ids = cache.itemIds();
        noteName(id, current.getString("name"));
        forgetThumb(id);
        return Map.of("written", target.getName(), "id", id);
    }

    /** The open item, unsaved edits included, copied into a new id. */
    synchronized Map<String, Object> duplicate(int id, boolean overwrite) throws IOException {
        if (current == null) throw new Engine.Refused("Pick an item to duplicate first");
        if (packed()) return savePacked(id);
        File target = patchFileFor(id);
        if (target.isFile() && !overwrite) {
            return Map.of(
                    "exists", Map.of("file", target.getAbsolutePath(), "bytes", target.length()));
        }
        ItemCache.ItemEntry copy = cache.load(id);
        for (String key : current.keys()) {
            if (LINK_KEYS.contains(key)) continue;
            String raw = current.raw(key);
            if (raw != null) copy.set(key, raw);
        }
        copy.set("id", String.valueOf(id));
        copy.save();
        ids = cache.itemIds();
        noteName(id, current.getString("name"));
        forgetThumb(id);
        return Map.of("written", copy.patchFile().getName(), "id", id);
    }

    /** The file as it would be written, unsaved edits included. */
    synchronized Map<String, Object> source() throws IOException {
        if (current == null) throw new Engine.Refused("No item is open");
        if (packed()) {
            // From a packed cache there is no patch file: a custom item is the server's JSON, a
            // game item is
            // the cache's. Each is shown for what it is, rather than a 1_patches path that is never
            // written.
            java.nio.file.Path folder = PackedSource.customItems();
            String custom =
                    folder == null ? null : com.ucm.packed.CustomItems.fileOf(folder, current.id);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("dirty", current.isDirty());
            if (custom != null) {
                java.nio.file.Path file = folder.resolve(custom);
                out.put("file", file.toAbsolutePath().toString());
                out.put("title", PackedSource.shown(file));
                out.put(
                        "lead",
                        current.isDirty()
                                ? "The server's file as it is now. Your unsaved changes are not in"
                                        + " it yet: saving writes only the fields you changed."
                                : "The server's file as it is now. The server builds the item from"
                                        + " it at its next start.");
                out.put("text", Files.readString(file, StandardCharsets.UTF_8));
            } else {
                out.put("title", "Item " + current.id + " in the packed cache");
                out.put(
                        "lead",
                        "The definition as the packed cache has it"
                                + (current.isDirty() ? ", unsaved changes included" : "")
                                + ". The server cannot change a game item: saving makes a new"
                                + " custom item in customs/items copying it.");
                out.put("text", current.completeText());
            }
            return out;
        }
        return Map.of(
                "file",
                current.patchFile().getAbsolutePath(),
                "text",
                current.completeText(),
                "dirty",
                current.isDirty());
    }

    /**
     * A fingerprint of the file's bytes, "" when it is absent - the Swing panel's {@code stampOf},
     * for the same reason: a recolour rewrites the same number of bytes, so length and time are not
     * enough.
     */
    private static String stampOf(File f) {
        if (f == null || !f.isFile()) return "";
        try {
            byte[] bytes = Files.readAllBytes(f.toPath());
            java.util.zip.CRC32 crc = new java.util.zip.CRC32();
            crc.update(bytes);
            return bytes.length + ":" + crc.getValue();
        } catch (IOException e) {
            // Unreadable is not unchanged: fail into asking, not overwriting.
            return "unreadable:" + System.nanoTime();
        }
    }

    // --- pictures ----------------------------------------------------------------------

    /**
     * The open item's model, for the page to draw on the graphics card.
     *
     * <p>Typed arrays go as little-endian base64. Everything the page needs to light and texture it
     * the way the client does is here; see {@link ModelRasteriser#mesh}.
     */
    synchronized Map<String, Object> mesh() {
        if (current == null) return null;
        ModelRasteriser.Mesh m = icons.mesh(current.id, current);
        if (m == null) return Map.of("id", current.id, "version", version, "none", true);
        Integer modelId = current.getInt("inventory_model");
        Map<String, Object> out =
                encodeMesh(
                        m,
                        current.id,
                        modelId == null ? null : cache.model(modelId),
                        icons.rasteriser(),
                        groundTextures);
        out.put("version", version);
        return out;
    }

    /**
     * An item's model as the page's item view takes it (itemgl.js decode) - here rather than in
     * {@link #mesh} so the Browser sends items the same way.
     *
     * @param raw the model as its file has it, for the colours before the item's recolours; null to
     *     use the recoloured ones
     */
    static Map<String, Object> encodeMesh(
            ModelRasteriser.Mesh m,
            int itemId,
            ModelDefinition raw,
            ModelRasteriser r,
            com.ucm.render.GroundTextures groundTextures) {
        ModelDefinition d = m.def;
        int n = d.vertexCount, f = d.faceCount;

        int[] vertices = new int[n * GameUnits.AXES];
        int[] normals = new int[n * NORMAL_FIELDS];
        for (int i = 0; i < n; i++) {
            int at = i * GameUnits.AXES;
            vertices[at] = d.vertexX[i];
            vertices[at + 1] = d.vertexY[i];
            vertices[at + 2] = d.vertexZ[i];
            com.ucm.model.rl.VertexNormal vn = d.vertexNormals == null ? null : d.vertexNormals[i];
            if (vn != null) {
                int nat = i * NORMAL_FIELDS;
                normals[nat] = vn.x;
                normals[nat + 1] = vn.y;
                normals[nat + 2] = vn.z;
                normals[nat + 3] = vn.magnitude;
            }
        }
        int[] faces = new int[f * GameUnits.CORNERS];
        int[] faceNormals = new int[f * GameUnits.AXES];
        short[] colours = new short[f];
        byte[] types = new byte[f];
        byte[] alphas = new byte[f];
        byte[] priorities = new byte[f];
        short[] textures = new short[f];
        float[] uvs = new float[f * FACE_UVS];
        Set<Integer> used = new LinkedHashSet<>();
        for (int i = 0; i < f; i++) {
            int at = i * GameUnits.CORNERS;
            faces[at] = d.faceIndices1[i];
            faces[at + 1] = d.faceIndices2[i];
            faces[at + 2] = d.faceIndices3[i];
            com.ucm.model.rl.FaceNormal fn = d.faceNormals == null ? null : d.faceNormals[i];
            if (fn != null) {
                int nat = i * GameUnits.AXES;
                faceNormals[nat] = fn.x;
                faceNormals[nat + 1] = fn.y;
                faceNormals[nat + 2] = fn.z;
            }
            colours[i] = d.faceColors == null ? 0 : d.faceColors[i];
            types[i] = d.faceRenderTypes == null ? 0 : d.faceRenderTypes[i];
            alphas[i] = d.faceTransparencies == null ? 0 : d.faceTransparencies[i];
            priorities[i] = d.faceRenderPriorities == null ? d.priority : d.faceRenderPriorities[i];
            short tex = d.faceTextures == null ? -1 : d.faceTextures[i];
            textures[i] = tex;
            if (tex != -1) {
                used.add((int) tex);
                float[] u = d.faceTextureUCoordinates[i], vv = d.faceTextureVCoordinates[i];
                if (u != null && vv != null) {
                    // Every corner's u, then every corner's v, as the page reads them.
                    System.arraycopy(u, 0, uvs, i * FACE_UVS, GameUnits.CORNERS);
                    System.arraycopy(
                            vv, 0, uvs, i * FACE_UVS + GameUnits.CORNERS, GameUnits.CORNERS);
                }
            }
        }

        // The model as the file has it, before this item's recolours, for the
        // palette card and for Ctrl+click: a recolour names the original.
        short[] source = colours;
        if (raw != null && raw.faceColors != null && raw.faceCount == f) source = raw.faceColors;

        List<Object> textureList = new ArrayList<>();
        for (int id : used) {
            int[] texels = r.texture(id);
            if (texels == null) continue;
            int[] scroll = r.textureScroll(id);
            Map<String, Object> t = new LinkedHashMap<>();
            t.put("id", id);
            t.put("size", (int) Math.round(Math.sqrt(texels.length)));
            t.put("texels", b64(texels));
            t.put("opaque", r.textureOpaque(id));
            t.put("direction", scroll[0]);
            t.put("speed", scroll[1]);
            t.put("animates", groundTextures != null && groundTextures.animates(id));
            textureList.add(t);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", itemId);
        out.put("vertexCount", n);
        out.put("faceCount", f);
        out.put("vertices", b64(vertices));
        out.put("normals", b64(normals));
        out.put("faces", b64(faces));
        out.put("faceNormals", b64(faceNormals));
        out.put("colours", b64(colours));
        out.put("sourceColours", b64(source));
        out.put("types", b64(types));
        out.put("alphas", b64(alphas));
        out.put("priorities", b64(priorities));
        out.put("textures", b64(textures));
        out.put("uvs", b64(uvs));
        out.put("textureSheets", textureList);
        out.put("ambient", m.ambient);
        out.put("contrast", m.contrast);
        out.put("xan2d", m.xan2d);
        out.put("yan2d", m.yan2d);
        out.put("zan2d", m.zan2d);
        out.put("zoom2d", m.zoom2d);
        out.put("radius", m.radius);
        return out;
    }

    /**
     * The client's colour table and sine tables, once per session: the page lights and projects
     * with the exact numbers the rasteriser uses.
     */
    synchronized Map<String, Object> tables() {
        need();
        return tablesOf(icons.rasteriser());
    }

    /** The same for any rasteriser - the Browser's item view needs them too. */
    static Map<String, Object> tablesOf(ModelRasteriser r) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("palette", b64(r.palette()));
        out.put("sine", b64(ModelRasteriser.sine()));
        out.put("cosine", b64(ModelRasteriser.cosine()));
        return out;
    }

    /** The Inventory view: the slot icon exactly as the client draws it, and a large one. */
    synchronized Map<String, Object> inventory() throws IOException {
        if (current == null) return Map.of();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("version", version);
        BufferedImage icon = icons.iconFor(current.id, current, 1);
        BufferedImage large = icon == null ? null : icons.large(current.id, current, LARGE_SCALE);
        out.put("icon", icon == null ? null : png(icon));
        out.put("large", large == null ? null : png(large));
        out.put("scale", LARGE_SCALE);
        return out;
    }

    /** The Ground view: the item as dropped, sized by its zoom2d. */
    synchronized Map<String, Object> ground() throws IOException {
        if (current == null) return Map.of();
        Integer model = current.getInt("inventory_model");
        ModelDefinition def = model == null ? null : cache.model(model);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("version", version);
        if (def == null) return out;
        ItemRenderer.View v = new ItemRenderer.View();
        v.xan2d = orZero(current.getInt("xan2d"));
        v.yan2d = orZero(current.getInt("yan2d"));
        v.zan2d = orZero(current.getInt("zan2d"));
        Integer zoom = current.getInt("zoom2d");
        v.zoom2d = zoom == null ? ItemRenderer.DEFAULT_ZOOM : zoom;
        v.xOffset2d = orZero(current.getInt("x_offset2d"));
        v.yOffset2d = orZero(current.getInt("y_offset2d"));
        v.autoFit = false;
        v.slotSizing = true;
        BufferedImage img =
                ItemRenderer.render(
                        def,
                        v,
                        current.pairs("replace_color"),
                        current.pairs("replace_texture"),
                        PREVIEW_WIDTH,
                        PREVIEW_HEIGHT,
                        PREVIEW_BACKGROUND);
        out.put("image", img == null ? null : png(img));
        out.put("zoom2d", v.zoom2d);
        return out;
    }

    /** List thumbnails, as saved. Missing ones are left out. */
    Map<String, Object> thumbs(List<Object> wanted) {
        Map<String, Object> out = new LinkedHashMap<>();
        synchronized (thumbLock) {
            if (thumbs == null) return out;
            for (Object o : wanted) {
                if (!(o instanceof Number num)) continue;
                int id = num.intValue();
                if (!thumbUris.containsKey(id)) {
                    String uri = null;
                    try {
                        BufferedImage img = thumbs.icon(id);
                        if (img != null) uri = png(img);
                    } catch (RuntimeException | StackOverflowError | IOException e) {
                        // One unrenderable item costs one thumbnail.
                    }
                    thumbUris.put(id, uri);
                }
                if (thumbUris.get(id) != null) out.put(String.valueOf(id), thumbUris.get(id));
            }
        }
        return out;
    }

    private void forgetThumb(int id) {
        synchronized (thumbLock) {
            thumbUris.remove(id);
            if (thumbs != null) thumbs.invalidate(id);
        }
    }

    // --- small settings ----------------------------------------------------------------

    synchronized Map<String, Object> setView(Map<String, Object> p) {
        if (p.get("grid") instanceof Boolean b) Prefs.editor(EDITOR_ID).putBoolean("grid", b);
        if (p.get("animate") instanceof Boolean b) Settings.setAnimateTextures(b);
        return state();
    }

    /** Recently used replacement colours, newest first - shared with the Swing picker. */
    synchronized List<Integer> recentColours() {
        String raw = Prefs.editor(EDITOR_ID).get("recentColours", "");
        List<Integer> out = new ArrayList<>();
        for (String part : raw.split(",")) {
            if (part.isBlank()) continue;
            try {
                out.add(Integer.parseInt(part.trim()));
            } catch (NumberFormatException ignored) {
                // A damaged entry costs one swatch.
            }
        }
        return out;
    }

    private void rememberColour(int hsl) {
        LinkedHashSet<Integer> ordered = new LinkedHashSet<>();
        ordered.add(hsl);
        ordered.addAll(recentColours());
        StringBuilder sb = new StringBuilder();
        int n = 0;
        for (Integer v : ordered) {
            if (n++ >= MAX_RECENT) break;
            if (sb.length() > 0) sb.append(',');
            sb.append(v);
        }
        Prefs.editor(EDITOR_ID).put("recentColours", sb.toString());
    }

    // --- encoding ----------------------------------------------------------------------

}
