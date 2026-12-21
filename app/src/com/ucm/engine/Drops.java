package com.ucm.engine;

import static com.ucm.engine.Encode.png;

import com.ucm.drops.DropArt;
import com.ucm.drops.DropJson;
import com.ucm.drops.DropPaths;
import com.ucm.drops.DropTable;

import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The Drop Table Editor, from the engine's side: one open drop file and everything done to it.
 *
 * <p>The desktop shell draws the editor; this holds the file. Every rule the Swing editor settled
 * stays here, in Java, next to the model it depends on - so the rates the page shows are {@link
 * DropTable}'s rates, and a file is written by {@link DropJson}'s format-preserving splices and
 * nothing else.
 *
 * <ul>
 *   <li>History is whole-file snapshots, and "unsaved" is a comparison with the text on disk rather
 *       than a flag, so undoing back to it clears it.
 *   <li>Every edit rebases the view on the serialized result, so what is shown is what would be
 *       saved.
 *   <li>An npc named by more than one file has its rates worked out against all of them, once the
 *       claim index for the world has been built.
 *   <li>Saving refreshes the in-game viewer's flattened copies, merged across every file that names
 *       the npc.
 * </ul>
 *
 * <p>The page names rows by their index in the document it was sent, and every document carries a
 * version. An edit that names a version other than the current one is refused, rather than applied
 * to whatever row now has that index.
 */
final class Drops {

    /**
     * The In game column's drop bonus and the server's rate reduction, in percent, go up to these.
     */
    private static final int MAX_BONUS = 500, MAX_REDUCTION = 99;

    /** Files that failed are named up to this many; the rest are only counted. */
    private static final int FAILURES_SHOWN = 5;

    /** A search lists at most this many npcs. */
    private static final int MAX_RESULTS = 200;

    static final String EDITOR_ID = "drop-table-editor";
    private static final int MAX_UNDO = 100;
    private static final int PORTRAIT = 112;
    private static final String NO_BROADCAST = "";

    private DropPaths paths = DropPaths.load(EDITOR_ID);
    private DropPaths.Slot world;
    private boolean boxMode;

    private DropTable current;
    private String currentName;
    private String baselineText;
    private String savedText;
    private final Deque<String> undo = new ArrayDeque<>();
    private final Deque<String> redo = new ArrayDeque<>();
    private int chosenNpc = -1;
    private int version;

    /** The rows the last document was built from, which edits name by index. */
    private List<DropTable.Row> shown = List.of();

    /** npc id to the files naming it, for the world being shown; null while it is built. */
    private volatile Map<Integer, List<String>> claims;

    private volatile DropPaths.Slot claimsFor;

    // Optional: without a cache the editor still works, on ids and comments.
    private File cacheRoot;
    private com.ucm.item.ItemCache itemCache;
    private com.ucm.item.ItemIcon itemIcons;
    private com.ucm.toml.Defs npcDefs;
    private com.ucm.render.GroundTextures npcTextures;
    private final Map<Integer, String> names = new HashMap<>();
    private final Map<Integer, String> icons = new HashMap<>();

    /** The item catalogue for "add item": ids first, names once the index is read. */
    private volatile List<Integer> catalogue;

    private volatile Map<Integer, String> catalogueNames = Map.of();
    private volatile boolean indexing;

    // --- where the files are --------------------------------------------------------

    synchronized Map<String, Object> state() {
        reloadPaths();
        Map<String, Object> out = new LinkedHashMap<>();
        List<Object> worlds = new ArrayList<>();
        for (DropPaths.Slot s : paths.configured()) {
            Map<String, Object> w = new LinkedHashMap<>();
            w.put("key", s.key);
            w.put("label", s.label());
            w.put("path", paths.get(s));
            worlds.add(w);
        }
        out.put("worlds", worlds);
        out.put("hasBoxes", paths.hasBoxes());
        out.put("hasViewer", paths.hasViewer());
        out.put("hasCache", itemCache != null);
        out.put("bonus", prefs().getDouble("dropRateBonus", 0));
        out.put("reduction", prefs().getDouble("rateReduction", DropTable.DEFAULT_REDUCTION));
        out.put("bonusMax", MAX_BONUS);
        out.put("reductionMax", MAX_REDUCTION);
        out.put("source", source());
        out.put("open", currentName);
        out.put("dirty", dirty());
        return out;
    }

    private Map<String, Object> source() {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("kind", boxMode ? "boxes" : "world");
        s.put("world", world == null ? null : world.key);
        return s;
    }

    /** Settings can change the folders at any time; this editor follows them. */
    private void reloadPaths() {
        paths = DropPaths.load(EDITOR_ID);
        // With a packed cache, item names, icons and search are its view's, for the server's own
        // tables
        // (ServerDrops); the drop folders set for a TOML cache's server are that server's.
        File root =
                com.ucm.Settings.usePacked()
                        ? com.ucm.packed.PackedView.tomlRoot().toFile()
                        : paths.cacheRoot();
        if (root == null ? cacheRoot != null : !root.equals(cacheRoot)) {
            useCache(root);
        }
        if (world != null && !paths.configured().contains(world)) {
            world = null;
        }
    }

    private void useCache(File root) {
        cacheRoot = root;
        names.clear();
        icons.clear();
        catalogue = null;
        catalogueNames = Map.of();
        itemCache = null;
        itemIcons = null;
        npcDefs = null;
        npcTextures = null;
        if (root == null) return;
        try {
            itemCache = com.ucm.Caches.items(root);
            itemIcons = com.ucm.Caches.icons(root);
            npcDefs =
                    com.ucm.Caches.npcs(
                            com.ucm.toml.CachePaths.from(itemCache.tomlRoot().toPath()));
            npcTextures = com.ucm.render.GroundTextures.from(itemCache.tomlRoot());
        } catch (RuntimeException ex) {
            // A bad cache costs names and icons, not the editor.
            itemCache = null;
            itemIcons = null;
            npcDefs = null;
            npcTextures = null;
        }
    }

    /**
     * Shows a world's npc tables, or the mystery boxes. The page has already dealt with unsaved
     * changes; the open file stays open until another is.
     */
    synchronized Map<String, Object> list(String kind, String worldKey) {
        reloadPaths();
        if ("boxes".equals(kind)) {
            if (!paths.hasBoxes())
                throw new Engine.Refused(
                        "No mystery box folder is set - see Settings, Drop tables");
            boxMode = true;
        } else {
            DropPaths.Slot slot = slot(worldKey);
            if (slot == null)
                slot = paths.configured().isEmpty() ? null : paths.configured().get(0);
            if (slot == null)
                throw new Engine.Refused(
                        "No drop table folders are set - see Settings, Drop tables");
            boxMode = false;
            if (slot != world || claims == null) {
                world = slot;
                indexClaimsInBackground(slot);
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("source", source());
        out.put("names", boxMode ? paths.boxTableNames() : paths.tableNames(world));
        out.put("folder", boxMode ? paths.boxes() : paths.get(world));
        return out;
    }

    private DropPaths.Slot slot(String key) {
        for (DropPaths.Slot s : paths.configured()) {
            if (s.key.equals(key)) return s;
        }
        return null;
    }

    private File fileFor(String name) {
        return boxMode ? paths.boxFileFor(name) : paths.fileFor(world, name);
    }

    // --- the open file -----------------------------------------------------------------

    synchronized Map<String, Object> open(String name) throws IOException {
        if (name == null) throw new Engine.Refused("No table named");
        File f = fileFor(name);
        if (f == null || !f.isFile()) throw new Engine.Refused(name + " is not in this folder");
        String text = Files.readString(f.toPath(), StandardCharsets.UTF_8);
        current = new DropTable(name, text);
        currentName = name;
        chosenNpc = -1;
        // History is per file: carried across, Ctrl+Z would paste one npc's
        // table over another's.
        undo.clear();
        redo.clear();
        baselineText = text;
        savedText = text;
        version++;
        return document();
    }

    synchronized Map<String, Object> document() {
        if (current == null) return null;
        List<DropTable.Row> rows = current.rows(externalWeightFor(displayNpc()));
        shown = rows;
        double bonus = prefs().getDouble("dropRateBonus", 0);
        double reduction = prefs().getDouble("rateReduction", DropTable.DEFAULT_REDUCTION);
        boolean exempt = current.exemptFromHalving();

        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("version", version);
        doc.put("name", currentName);
        File f = fileFor(currentName);
        doc.put("file", f);
        boolean box = current.subject() == DropTable.Subject.BOX;
        doc.put("kind", box ? "box" : "npc");
        doc.put("keys", current.keys());
        doc.put("npcIds", current.npcIds());
        doc.put("dirty", dirty());
        doc.put("canUndo", !undo.isEmpty());
        doc.put("canRedo", !redo.isEmpty());
        doc.put("hasGuaranteed", current.hasGuaranteed());
        doc.put("exempt", exempt);
        doc.put("shared", sharedNotice());

        List<Object> sections = new ArrayList<>();
        int drops = 0;
        int i = 0;
        while (i < rows.size()) {
            DropTable.Row head = rows.get(i);
            boolean titled = head.type != DropTable.RowType.ITEM;
            int first = titled ? i + 1 : i;
            int end = first;
            while (end < rows.size() && rows.get(end).type == DropTable.RowType.ITEM) end++;

            Map<String, Object> sec = new LinkedHashMap<>();
            sec.put(
                    "kind",
                    head.type == DropTable.RowType.GUARANTEED_HEADER
                            ? "guaranteed"
                            : head.type == DropTable.RowType.TABLE_HEADER ? "table" : "loose");
            sec.put("row", titled ? i : null);
            sec.put("label", titled ? head.label : "Drops");
            sec.put("depth", head.depth);
            if (head.type == DropTable.RowType.TABLE_HEADER) {
                sec.put("weight", head.weight == null ? null : current.json().textOf(head.weight));
                sec.put("percent", DropTable.percent(head.chance));
                sec.put("oneIn", DropTable.oneIn(head.chance));
            }
            List<Object> items = new ArrayList<>();
            Map<Integer, Integer> seen = new LinkedHashMap<>();
            Map<Integer, String> seenNames = new LinkedHashMap<>();
            for (int r = first; r < end; r++) {
                DropTable.Row row = rows.get(r);
                items.add(itemRow(r, row, box, exempt, reduction, bonus));
                drops++;
                if (row.itemId != null) {
                    seen.merge(row.itemId, 1, Integer::sum);
                    seenNames.putIfAbsent(row.itemId, label(row));
                }
            }
            sec.put("items", items);
            // Two rows for one item each roll on their own weight, so the item
            // drops more often than either line says. Not an error the file can
            // report - only something to point out.
            List<Object> dupes = new ArrayList<>();
            for (Map.Entry<Integer, Integer> e : seen.entrySet()) {
                if (e.getValue() > 1)
                    dupes.add(Map.of("name", seenNames.get(e.getKey()), "count", e.getValue()));
            }
            sec.put("duplicates", dupes);
            sections.add(sec);
            i = end > first ? end : i + 1;
        }
        doc.put("sections", sections);
        doc.put("drops", drops);
        return doc;
    }

    private Map<String, Object> itemRow(
            int index,
            DropTable.Row row,
            boolean box,
            boolean exempt,
            double reduction,
            double bonus) {
        DropJson json = current.json();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("row", index);
        m.put("name", label(row));
        m.put("itemId", row.itemId);
        m.put("id", row.id == null ? null : json.textOf(row.id));
        m.put("min", row.min == null ? null : json.textOf(row.min));
        m.put("max", row.max == null ? null : json.textOf(row.max));
        m.put("weight", row.weight == null ? null : json.textOf(row.weight));
        m.put("broadcast", row.broadcast);
        m.put("always", row.alwaysWithTable);
        m.put("depth", row.depth);
        m.put("chance", row.chance);
        m.put("percent", DropTable.percent(row.chance));
        m.put("oneIn", DropTable.oneIn(row.chance));
        // Only an npc's death goes through the halving and the drop-rate bonus
        // (NPCCombat, on newDrops). A box is opened with a plain weighted
        // rollItem() on its own table, so its table rate is the rate players get.
        m.put(
                "inGame",
                box
                        ? null
                        : row.chance >= 1
                                ? "always"
                                : "1 in "
                                        + DropTable.compactRate(
                                                DropTable.inGameRate(
                                                        row.rounded,
                                                        exempt,
                                                        reduction,
                                                        bonus,
                                                        false)));
        return m;
    }

    /** The cache's name when there is one, then the file's comment, then the id. */
    private String label(DropTable.Row row) {
        String cached = row.itemId == null ? null : nameFor(row.itemId);
        if (cached != null && !cached.isEmpty()) return cached;
        if (row.comment != null && !row.comment.isEmpty()) return row.comment.trim();
        return "item " + row.itemId;
    }

    private boolean dirty() {
        return baselineText != null && !baselineText.equals(savedText);
    }

    // --- edits ------------------------------------------------------------------------

    /**
     * One edit, named by the row index of the document the page is showing.
     *
     * @return the rebuilt document
     */
    synchronized Map<String, Object> edit(Map<String, Object> p) {
        if (current == null) throw new Engine.Refused("No table is open");
        Object v = p.get("version");
        if (!(v instanceof Number n) || n.intValue() != version) {
            throw new Engine.Refused("The table changed while that was on its way - try again");
        }
        String op = Json.str(p, "op");
        DropJson json = current.json();
        switch (op == null ? "" : op) {
            case "set" -> set(row(p, "row"), Json.str(p, "field"), Json.str(p, "value"));
            case "move" -> {
                DropTable.Row row = row(p, "row");
                DropJson.Node container = current.containerOf(row);
                int delta = ((Number) p.getOrDefault("delta", 0)).intValue();
                if (container != null && json.moveElement(container, row.node, delta)) afterEdit();
            }
            case "moveTo" -> {
                DropTable.Row row = row(p, "row");
                DropJson.Node container = current.containerOf(row);
                Object at = p.get("index");
                int index = "end".equals(at) ? Integer.MAX_VALUE : ((Number) at).intValue();
                if (container != null && json.moveElementTo(container, row.node, index))
                    afterEdit();
            }
            case "remove" -> {
                DropTable.Row row = row(p, "row");
                DropJson.Node container = current.containerOf(row);
                if (container != null) {
                    json.removeElement(container, row.node);
                    afterEdit();
                }
            }
            case "rename" -> {
                DropTable.Row row = row(p, "row");
                String name = Json.str(p, "name");
                if (name == null || name.isBlank() || row.type != DropTable.RowType.TABLE_HEADER)
                    break;
                json.setString(row.node.get("name"), name.trim());
                afterEdit();
            }
            case "addItem" -> {
                DropTable.Row row = row(p, "row");
                DropJson.Node container =
                        switch (row.type) {
                            case GUARANTEED_HEADER -> row.node;
                            case TABLE_HEADER -> row.node.get("items");
                            default -> current.containerOf(row);
                        };
                int id = itemId(p);
                if (container == null)
                    throw new Engine.Refused("There is nowhere in that table to add to");
                // Named in a comment the way the files do, so the label
                // survives for anyone opening this without a cache.
                String text =
                        row.type == DropTable.RowType.GUARANTEED_HEADER
                                        || container == guaranteedNode()
                                ? DropTable.newGuaranteedText(id, 1, 1, nameFor(id))
                                : DropTable.newItemText(id, 1, 1, 1, nameFor(id));
                if (row.type == DropTable.RowType.ITEM) {
                    // "Add item below" means below this one. The Swing editor
                    // appended to the end of the table whatever the menu said.
                    json.insertElement(container, json.indexOf(container, row.node) + 1, text);
                } else {
                    json.addElement(container, text);
                }
                afterEdit();
            }
            case "addGuaranteed" -> {
                int id = itemId(p);
                DropJson.Node list = current.guaranteedList(true);
                if (list == null) {
                    afterEdit();
                    list = current.guaranteedList(false);
                    if (list == null)
                        throw new Engine.Refused("Could not add a guaranteed section");
                }
                current.json().addElement(list, DropTable.newGuaranteedText(id, 1, 1, nameFor(id)));
                afterEdit();
            }
            case "removeGuaranteed" -> {
                current.removeGuaranteed();
                afterEdit();
            }
            case "addTable" -> {
                String name = Json.str(p, "name");
                if (name == null || name.isBlank())
                    throw new Engine.Refused("A table needs a name");
                DropJson.Node list = current.tableList(true);
                if (list == null) {
                    afterEdit();
                    list = current.tableList(false);
                    if (list == null)
                        throw new Engine.Refused("Could not add a table to this file");
                }
                current.json()
                        .addElement(
                                list,
                                DropTable.newTableText(
                                        name.trim(), 1, current.json().indentOf(list)));
                afterEdit();
            }
            case "drag" -> drag(row(p, "row"), ((Number) p.get("before")).intValue());
            default -> throw new Engine.Refused("Unknown edit: " + op);
        }
        return document();
    }

    private DropJson.Node guaranteedNode() {
        return current.guaranteedList(false);
    }

    private DropTable.Row row(Map<String, Object> p, String key) {
        Object v = p.get(key);
        if (!(v instanceof Number n) || n.intValue() < 0 || n.intValue() >= shown.size()) {
            throw new Engine.Refused("No such row");
        }
        return shown.get(n.intValue());
    }

    private static int itemId(Map<String, Object> p) {
        Object v = p.get("itemId");
        if (v instanceof Number n && n.intValue() >= 0) return n.intValue();
        throw new Engine.Refused("Which item?");
    }

    /** A cell, exactly as the Swing table committed one - retyping a value is not a change. */
    private void set(DropTable.Row row, String field, String value) {
        DropJson json = current.json();
        if ("weight".equals(field) && row.type == DropTable.RowType.TABLE_HEADER) {
            setNumber(row.weight, value);
            return;
        }
        if (row.type != DropTable.RowType.ITEM)
            throw new Engine.Refused("That row has no " + field);
        if ("broadcast".equals(field)) {
            String pick = value == null ? NO_BROADCAST : value.trim();
            String was = row.broadcast == null ? NO_BROADCAST : row.broadcast;
            if (pick.equals(was)) return;
            if (pick.isEmpty()) {
                json.removeMember(row.node, "broadcast");
            } else {
                json.putMember(
                        row.node,
                        "broadcast",
                        '"' + pick.replace("\\", "\\\\").replace("\"", "\\\"") + '"');
            }
            afterEdit();
            return;
        }
        DropJson.Node node =
                switch (field == null ? "" : field) {
                    case "id" -> row.id;
                    case "min" -> row.min;
                    case "max" -> row.max;
                    case "weight" -> row.weight;
                    default -> throw new Engine.Refused("Unknown field " + field);
                };
        setNumber(node, value);
    }

    private void setNumber(DropJson.Node node, String value) {
        if (node == null) throw new Engine.Refused("That value is not in the file");
        int parsed;
        try {
            parsed = Integer.parseInt(value == null ? "" : value.trim());
        } catch (NumberFormatException e) {
            throw new Engine.Refused("Enter a whole number");
        }
        if (parsed < 0) throw new Engine.Refused("Negative values are not allowed");
        Integer was = current.json().intOf(node);
        if (was != null && was == parsed) return;
        current.json().setNumber(node, parsed);
        // Every rate in the file can move when one number does.
        afterEdit();
    }

    /**
     * A drop dragged to a new place: within its list a reorder, into another list a cut and paste
     * that keeps its id, amounts, weight and broadcast.
     *
     * @param before the row it was dropped in front of, or the row count for the end
     */
    private void drag(DropTable.Row moving, int before) {
        if (moving.type != DropTable.RowType.ITEM)
            throw new Engine.Refused("Only drops can be dragged");
        DropJson json = current.json();
        DropJson.Node from = current.containerOf(moving);
        Object[] target = targetOf(before);
        if (from == null || target == null) return;
        DropJson.Node into = (DropJson.Node) target[0];
        int index = (Integer) target[1];
        if (from == into) {
            if (json.indexOf(from, moving.node) < index) index--;
            if (!json.moveElementTo(from, moving.node, index)) return;
        } else {
            String text = json.elementText(moving.node);
            String name = moving.itemId == null ? null : nameFor(moving.itemId);
            if (name == null) name = moving.comment;
            json.removeElement(from, moving.node);
            json.insertElement(
                    into, index, name == null || name.isEmpty() ? text : text + " //" + name);
        }
        afterEdit();
    }

    /**
     * Which list a drop in front of this row lands in, and where. As the Swing editor's RowMover.
     */
    private Object[] targetOf(int before) {
        List<DropTable.Row> all = shown;
        if (all.isEmpty()) return null;
        int probe = Math.min(before, all.size()) - 1;
        while (probe >= 0) {
            DropTable.Row r = all.get(probe);
            if (r.type == DropTable.RowType.ITEM) {
                DropJson.Node container = current.containerOf(r);
                return container == null
                        ? null
                        : new Object[] {container, current.json().indexOf(container, r.node) + 1};
            }
            if (r.type == DropTable.RowType.TABLE_HEADER) {
                DropJson.Node items = r.node.get("items");
                return items == null ? null : new Object[] {items, 0};
            }
            if (r.type == DropTable.RowType.GUARANTEED_HEADER) {
                return new Object[] {r.node, 0};
            }
            probe--;
        }
        return null;
    }

    /**
     * Rebases on the serialized result, so the view is what would be saved - the pending-change
     * maps inside DropJson are not in the parsed nodes, and a new drop simply never appeared until
     * this was done.
     */
    private void afterEdit() {
        String after = current.serialize();
        if (after.equals(baselineText)) {
            return;
        }
        if (baselineText != null) {
            undo.push(baselineText);
            while (undo.size() > MAX_UNDO) undo.removeLast();
            redo.clear();
        }
        baselineText = after;
        current = new DropTable(currentName, after);
        version++;
    }

    synchronized Map<String, Object> undo() {
        if (current == null || undo.isEmpty()) return document();
        redo.push(baselineText);
        snapshot(undo.pop());
        return document();
    }

    synchronized Map<String, Object> redo() {
        if (current == null || redo.isEmpty()) return document();
        undo.push(baselineText);
        snapshot(redo.pop());
        return document();
    }

    private void snapshot(String text) {
        baselineText = text;
        current = new DropTable(currentName, text);
        version++;
    }

    /** Forgets unsaved edits by reading the file again. */
    synchronized Map<String, Object> revert() throws IOException {
        return currentName == null ? null : open(currentName);
    }

    // --- saving -------------------------------------------------------------------------

    /**
     * The worlds a save could go to, for the page to ask about. The world on screen is always on;
     * the rest remember what was chosen last time. Empty for a box, which has one folder and
     * nothing to choose.
     */
    synchronized List<Object> saveTargets() {
        List<Object> out = new ArrayList<>();
        if (current == null || boxMode) return out;
        java.util.prefs.Preferences remembered = prefs().node("saveTo");
        for (DropPaths.Slot s : paths.configured()) {
            File f = paths.fileFor(s, currentName);
            Map<String, Object> t = new LinkedHashMap<>();
            t.put("key", s.key);
            t.put("label", s.label());
            t.put("exists", f != null && f.isFile());
            t.put("current", s == world);
            t.put("checked", s == world || remembered.getBoolean(s.key, false));
            out.add(t);
        }
        return out;
    }

    synchronized Map<String, Object> save(List<Object> targets) throws IOException {
        if (current == null) throw new Engine.Refused("No table is open");
        if (!boxMode && world == null) throw new Engine.Refused("Pick a world to save to");
        String text = current.serialize();
        List<String> written = new ArrayList<>();
        if (boxMode) {
            File f = paths.boxFileFor(currentName);
            Files.writeString(f.toPath(), text, StandardCharsets.UTF_8);
            written.add("Mystery boxes");
        } else {
            Set<String> keys = new LinkedHashSet<>();
            for (Object t : targets) keys.add(String.valueOf(t));
            keys.add(world.key);
            java.util.prefs.Preferences remembered = prefs().node("saveTo");
            for (DropPaths.Slot s : paths.configured()) {
                boolean on = keys.contains(s.key);
                if (s != world) remembered.putBoolean(s.key, on);
                if (!on) continue;
                File f = paths.fileFor(s, currentName);
                if (f == null) continue;
                Files.writeString(f.toPath(), text, StandardCharsets.UTF_8);
                written.add(s.label());
            }
        }
        int viewer = writeViewerCopies();
        claims = null;
        claimsFor = null;
        if (!boxMode) indexClaimsInBackground(world);

        current = new DropTable(currentName, text);
        savedText = text;
        baselineText = text;
        version++;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("written", written);
        out.put("viewerFiles", viewer);
        out.put("document", document());
        return out;
    }

    /**
     * Refreshes the in-game drop viewer's copy for every npc the open table covers - merged with
     * any other file naming the same npc, as the server merges them. Nothing for a box, or with no
     * viewer folder.
     */
    private int writeViewerCopies() throws IOException {
        if (boxMode || !paths.hasViewer() || current == null || !current.hasViewerContent())
            return 0;
        Map<Integer, List<String>> index =
                claims != null && claimsFor == world ? claims : buildClaims(world);
        int written = 0;
        for (int npcId : current.npcIds()) {
            File target = paths.viewerFileFor(npcId);
            if (target == null) continue;
            List<String> contributors = index.get(npcId);
            String json =
                    contributors == null || contributors.isEmpty()
                            ? current.viewerJson()
                            : combinedViewerJson(npcId, contributors);
            Files.writeString(target.toPath(), json, StandardCharsets.UTF_8);
            written++;
        }
        return written;
    }

    private String combinedViewerJson(int npcId, List<String> tableNames) throws IOException {
        List<DropTable> sources = new ArrayList<>();
        for (String name : tableNames) {
            File src = paths.fileFor(world, name);
            if (src == null || !src.isFile()) continue;
            sources.add(
                    name.equals(currentName) && current != null
                            ? current
                            : new DropTable(
                                    name, Files.readString(src.toPath(), StandardCharsets.UTF_8)));
        }
        return DropTable.viewerJsonFor(npcId, sources);
    }

    /**
     * Regenerates viewer copies without an edit to hang them off - the copies went stale in bulk,
     * so the tables needing it are the ones nobody opens.
     */
    Map<String, Object> rebuildViewer(boolean everything) throws IOException {
        DropPaths.Slot slot;
        List<String> names;
        synchronized (this) {
            reloadPaths();
            if (!paths.hasViewer())
                throw new Engine.Refused(
                        "No drop viewer folder is set - see Settings, Drop tables");
            if (boxMode || world == null)
                throw new Engine.Refused("Pick a world first - boxes have no viewer copies");
            slot = world;
            names =
                    everything
                            ? paths.tableNames(slot)
                            : currentName == null ? List.of() : List.of(currentName);
        }
        Map<Integer, List<String>> byNpc = new LinkedHashMap<>();
        int tables = 0, skipped = 0;
        List<String> failed = new ArrayList<>();
        for (String name : names) {
            File src = paths.fileFor(slot, name);
            if (src == null || !src.isFile()) continue;
            try {
                DropTable t =
                        new DropTable(name, Files.readString(src.toPath(), StandardCharsets.UTF_8));
                if (!t.hasViewerContent()) {
                    skipped++;
                    continue;
                }
                for (int id : t.npcIds())
                    byNpc.computeIfAbsent(id, k -> new ArrayList<>()).add(name);
                tables++;
            } catch (IOException | RuntimeException ex) {
                if (failed.size() < FAILURES_SHOWN) failed.add(name);
            }
        }
        int files = 0;
        for (Map.Entry<Integer, List<String>> e : byNpc.entrySet()) {
            File target = paths.viewerFileFor(e.getKey());
            if (target == null) continue;
            try {
                List<DropTable> sources = new ArrayList<>();
                for (String name : e.getValue()) {
                    File src = paths.fileFor(slot, name);
                    sources.add(
                            new DropTable(
                                    name, Files.readString(src.toPath(), StandardCharsets.UTF_8)));
                }
                Files.writeString(
                        target.toPath(),
                        DropTable.viewerJsonFor(e.getKey(), sources),
                        StandardCharsets.UTF_8);
                files++;
            } catch (IOException | RuntimeException ex) {
                if (failed.size() < FAILURES_SHOWN) failed.add("npc " + e.getKey());
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("files", files);
        out.put("tables", tables);
        out.put("skipped", skipped);
        out.put("failed", failed);
        return out;
    }

    synchronized Map<String, Object> fileText() {
        if (current == null) throw new Engine.Refused("No table is open");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("file", fileFor(currentName));
        out.put("text", current.serialize());
        out.put("dirty", dirty());
        return out;
    }

    // --- shared npcs ---------------------------------------------------------------------

    private void indexClaimsInBackground(DropPaths.Slot slot) {
        claims = null;
        claimsFor = null;
        Thread t =
                new Thread(
                        () -> {
                            Map<Integer, List<String>> built = buildClaims(slot);
                            synchronized (Drops.this) {
                                if (slot != world) return; // a newer world took over
                                claims = built;
                                claimsFor = slot;
                            }
                            // Only the few tables that share an npc change; the page asks again.
                            Engine.event("drops.claims", Map.of("world", slot.key));
                        },
                        "drop-claims-index");
        t.setDaemon(true);
        t.start();
    }

    private Map<Integer, List<String>> buildClaims(DropPaths.Slot slot) {
        Map<Integer, List<String>> found = new LinkedHashMap<>();
        for (String name : paths.tableNames(slot)) {
            File src = paths.fileFor(slot, name);
            if (src == null || !src.isFile()) continue;
            try {
                DropTable t =
                        new DropTable(name, Files.readString(src.toPath(), StandardCharsets.UTF_8));
                if (!t.hasViewerContent()) continue;
                for (int id : t.npcIds())
                    found.computeIfAbsent(id, k -> new ArrayList<>()).add(name);
            } catch (IOException | RuntimeException ignored) {
                // A table we cannot read contributes nothing.
            }
        }
        return found;
    }

    /** Table weights other files contribute for this npc. Zero for almost every npc. */
    private int externalWeightFor(int npcId) {
        Map<Integer, List<String>> index = claims;
        if (index == null || claimsFor != world || boxMode || currentName == null) return 0;
        List<String> contributors = index.get(npcId);
        if (contributors == null || contributors.size() < 2) return 0;
        int extra = 0;
        for (String name : contributors) {
            if (name.equals(currentName)) continue;
            File src = paths.fileFor(world, name);
            if (src == null || !src.isFile()) continue;
            try {
                extra +=
                        new DropTable(name, Files.readString(src.toPath(), StandardCharsets.UTF_8))
                                .tableWeightFor(npcId);
            } catch (IOException | RuntimeException ignored) {
                // Unreadable sibling: better a slightly optimistic rate than none.
            }
        }
        return extra;
    }

    private int displayNpc() {
        List<Integer> ids = current == null ? List.of() : current.npcIds();
        if (ids.isEmpty()) return -1;
        return ids.contains(chosenNpc) ? chosenNpc : ids.get(0);
    }

    /** Said only when this table shares an npc; a picker only when the rates differ by npc. */
    private Map<String, Object> sharedNotice() {
        if (current == null || boxMode || claims == null || claimsFor != world) return null;
        List<Integer> ids = current.npcIds();
        boolean any = false;
        boolean varies = false;
        int firstWeight = -1;
        for (int id : ids) {
            int w = externalWeightFor(id);
            if (w > 0) any = true;
            if (firstWeight < 0) firstWeight = w;
            else if (w != firstWeight) varies = true;
        }
        if (!any) return null;
        int shownNpc = displayNpc();
        List<String> others = new ArrayList<>(claims.getOrDefault(shownNpc, List.of()));
        others.remove(currentName);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("npc", shownNpc);
        out.put("others", others);
        out.put("ids", varies ? ids : List.of());
        return out;
    }

    synchronized Map<String, Object> chooseNpc(int id) {
        chosenNpc = id;
        return document();
    }

    synchronized Map<String, Object> setRates(Map<String, Object> p) {
        if (p.get("bonus") instanceof Number b)
            prefs().putDouble("dropRateBonus", clamp(b.doubleValue(), 0, MAX_BONUS));
        if (p.get("reduction") instanceof Number r)
            prefs().putDouble("rateReduction", clamp(r.doubleValue(), 0, MAX_REDUCTION));
        return document();
    }

    private static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static java.util.prefs.Preferences prefs() {
        return com.ucm.Prefs.editor(EDITOR_ID);
    }

    // --- names, icons and pictures ------------------------------------------------------

    private String nameFor(int itemId) {
        if (itemCache == null) return null;
        if (names.containsKey(itemId)) return names.get(itemId);
        String name = null;
        try {
            com.ucm.item.ItemCache.ItemEntry e = itemCache.load(itemId);
            name = e.getString("name");
            // A noted item takes its name from the item it notes; one hop only.
            if ((name == null || name.isEmpty()) && e.getInt("noted_id") != null) {
                String base = itemCache.load(e.getInt("noted_id")).getString("name");
                if (base != null && !base.isEmpty()) name = base + " (noted)";
            }
        } catch (IOException | RuntimeException ex) {
            // Missing item, missing name; the comment is the fallback.
        }
        names.put(itemId, name);
        return name;
    }

    /** The client's own icons, as images the page can show. Missing ones are left out. */
    synchronized Map<String, Object> icons(List<Object> ids) {
        // The server tables' page (ServerDrops) asks for icons without listing these folders first.
        reloadPaths();
        Map<String, Object> out = new LinkedHashMap<>();
        if (itemIcons == null) return out;
        for (Object o : ids) {
            if (!(o instanceof Number n)) continue;
            int id = n.intValue();
            if (!icons.containsKey(id)) {
                String uri = null;
                try {
                    BufferedImage img = itemIcons.icon(id);
                    if (img != null) uri = png(img);
                } catch (RuntimeException | StackOverflowError | IOException e) {
                    // One unrenderable item costs one icon.
                }
                icons.put(id, uri);
            }
            if (icons.get(id) != null) out.put(String.valueOf(id), icons.get(id));
        }
        return out;
    }

    /** What a portrait is of, as browser.preview is asked for it: the home screen draws it larger. */
    static Map<String, Object> subject(Browser.Kind kind, List<Integer> ids) {
        return Map.of("kind", kind.name(), "ids", ids);
    }

    synchronized Map<String, Object> portrait() throws IOException {
        if (current == null) return Map.of();
        boolean box = current.subject() == DropTable.Subject.BOX;
        BufferedImage art =
                box
                        ? DropArt.box(current.itemId(), itemCache, itemIcons, PORTRAIT)
                        : DropArt.npc(current.npcIds(), npcDefs, itemCache, npcTextures, PORTRAIT);
        if (art == null) return Map.of();
        return Map.of(
                "image",
                png(art),
                "name",
                currentName,
                "subject",
                box
                        ? subject(Browser.Kind.ITEMS, List.of(current.itemId()))
                        : subject(Browser.Kind.NPCS, current.npcIds()));
    }

    /**
     * Items for "add item", by any word of the name or the id - "twisted bow" finds the Zaryte
     * twisted bow. Ids answer at once; names arrive when the shared name index has been read, which
     * the first time takes a while.
     */
    Map<String, Object> searchItems(String query) {
        synchronized (this) {
            reloadPaths();
        }
        if (itemCache == null)
            throw new Engine.Refused("Set a cache to search items - or type an id");
        List<Integer> ids = catalogue;
        if (ids == null) {
            synchronized (this) {
                if (catalogue == null) {
                    catalogue = ids = itemCache.itemIds();
                    loadNamesInBackground(ids);
                } else {
                    ids = catalogue;
                }
            }
        }
        Map<Integer, String> known = catalogueNames;
        String[] terms = query == null ? new String[0] : query.trim().toLowerCase().split("\\s+");
        List<Object> results = new ArrayList<>();
        int matches = 0;
        for (Integer id : ids) {
            String name = known.get(id);
            String haystack = (id + " " + (name == null ? "" : name)).toLowerCase();
            boolean all = true;
            for (String t : terms) {
                if (!t.isEmpty() && !haystack.contains(t)) {
                    all = false;
                    break;
                }
            }
            if (!all) continue;
            matches++;
            if (results.size() < MAX_RESULTS)
                results.add(Map.of("id", id, "name", name == null ? "" : name));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("results", results);
        out.put("matches", matches);
        out.put("total", ids.size());
        out.put("indexing", indexing);
        return out;
    }

    private void loadNamesInBackground(List<Integer> ids) {
        indexing = true;
        com.ucm.item.ItemCache cache = itemCache;
        Thread t =
                new Thread(
                        () -> {
                            try {
                                java.nio.file.Path root = cache.tomlRoot().toPath();
                                com.ucm.toml.CachePaths cp = com.ucm.toml.CachePaths.from(root);
                                catalogueNames =
                                        com.ucm.Caches.names(
                                                "items",
                                                cp.tomlRoot(),
                                                cp.itemDirs(),
                                                () -> {
                                                    Map<Integer, String> found =
                                                            new LinkedHashMap<>();
                                                    for (Integer id : ids) {
                                                        try {
                                                            String n =
                                                                    cache.load(id)
                                                                            .getString("name");
                                                            if (n != null && !n.isEmpty())
                                                                found.put(id, n);
                                                        } catch (Exception ignored) {
                                                            // One unreadable item costs one name.
                                                        }
                                                    }
                                                    return found;
                                                },
                                                id -> {
                                                    try {
                                                        return cache.load(id).getString("name");
                                                    } catch (Exception e) {
                                                        return null;
                                                    }
                                                });
                            } finally {
                                indexing = false;
                                Engine.event("drops.names", Map.of("count", catalogueNames.size()));
                            }
                        },
                        "drop-item-names");
        t.setDaemon(true);
        t.start();
    }
}
