package com.ucm.drops;

import com.ucm.packed.JsonText;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One drop table file of a server that keeps its tables as the OSRS Wiki writes them ({@code
 * data/drops}, one JSON file per monster, shared table or casket), read and changed in place.
 *
 * <p>The server owns the format (its {@code DropTables.kt}, read 2026-11-28): {@code always} (every
 * kill), {@code main} with its {@code rolls}, an optional {@code preroll} and the {@code drops}
 * rolled by rate, and {@code tertiary} (each on its own); a shared table has only {@code drops}, a
 * casket a {@code rolls} range and {@code main} and {@code tertiary}. An entry is an item ({@code
 * obj} by symbol name, or {@code id}), a {@code clue} tier, a {@code table} (a shared one, rolled
 * where it is named), a {@code talisman} or {@code nothing}, each with a {@code rate} written as
 * the wiki writes it ({@code 5/128}).
 *
 * <p>A main table can also hold named tables (the server's {@code DropTables.kt}, 2026-12-11):
 * {@code {"name": "Rare", "rate": "8%", "drops": [...]}}, picked at its rate and then giving one of
 * its drops by their rates within it. Its drops are addressed by the table's index in the section
 * and theirs in it; written with the table's own keys on its first line and a drop a line.
 *
 * <p>A raid's rewards (the server's {@code RaidTables.kt}, 2026-12-20) are four lists, each {@code
 * {"about": "...", "drops": [...]}}: {@code uniques} and {@code common}, one picked by rate, and
 * {@code extras} and {@code boxes}, each rolled on its own. An entry can have a {@code hard_rate}
 * for the raid's harder mode, {@code points} (how many make one of it) and, where the raid's code
 * works its chance out, {@code chance}, that rule in words. A casket can hold a raid's uniques:
 * {@code {"table": "raids/Chambers_of_Xeric", "rate": "1/1"}}.
 *
 * <p>Every entry is one object on one line, and an edit changes that line and nothing else: the
 * rest of the file, its order and its spacing, stay as the converter and people wrote them. The
 * files are CRLF in a Windows checkout (832 of 835), read as LF and written back as they came.
 */
public final class ServerDropFile {

    /** The lists a file can hold, by where they are in it. */
    public enum Section {
        ALWAYS("always", null, "Always"),
        PREROLL("preroll", "main", "Pre-roll"),
        MAIN("drops", "main", "Main table"),
        TERTIARY("tertiary", null, "Tertiary"),
        SHARED("drops", null, "Table"),
        UNIQUES("drops", "uniques", "Uniques"),
        COMMON("drops", "common", "Normal loot"),
        EXTRAS("drops", "extras", "Extras"),
        BOXES("drops", "boxes", "Mystery boxes");

        public final String key;
        public final String parent;
        public final String label;

        Section(String key, String parent, String label) {
            this.key = key;
            this.parent = parent;
            this.label = label;
        }
    }

    /** The order keys are written in when an entry gains one, as the converter writes them. */
    private static final List<String> KEY_ORDER =
            List.of(
                    "obj",
                    "id",
                    "clue",
                    "table",
                    "nothing",
                    "talisman",
                    "rate",
                    "hard_rate",
                    "chance",
                    "amount",
                    "points",
                    "rolls",
                    "noted",
                    "with",
                    "on_kill",
                    "when",
                    "note");

    public final String name;
    private String text;
    private boolean crlf;
    private JsonText.Node root;

    private ServerDropFile(String name, String fileText) {
        this.name = name;
        crlf = fileText.contains("\r\n") && fileText.replace("\r\n", "").indexOf('\n') < 0;
        text = crlf ? fileText.replace("\r\n", "\n") : fileText;
        reparse();
    }

    public static ServerDropFile read(Path file, String name) throws IOException {
        return new ServerDropFile(name, Files.readString(file, StandardCharsets.UTF_8));
    }

    public static ServerDropFile of(String name, String fileText) {
        return new ServerDropFile(name, fileText);
    }

    /** The file as it would be written: with the line endings it came with. */
    public String fileText() {
        return crlf ? text.replace("\n", "\r\n") : text;
    }

    /** Replaces the whole text (undo, redo). */
    public void restore(String fileText) {
        crlf = fileText.contains("\r\n") && fileText.replace("\r\n", "").indexOf('\n') < 0;
        text = crlf ? fileText.replace("\r\n", "\n") : fileText;
        reparse();
    }

    private void reparse() {
        root = JsonText.parse(text);
    }

    // --- reading -------------------------------------------------------------------------

    /** What kind of file this is, from what it holds. */
    public String kind() {
        Map<String, JsonText.Node> o = root.object();
        if (o == null) return "unknown";
        if (o.containsKey("npcs")) return "npc";
        if (o.containsKey("raid")) return "raid";
        if (o.containsKey("rolls")) return "casket";
        if (o.containsKey("drops")) return "shared";
        return "npc";
    }

    public Map<String, Object> top() {
        @SuppressWarnings("unchecked")
        Map<String, Object> m = (Map<String, Object>) JsonText.plain(root);
        return m;
    }

    /** The sections this kind of file can hold, in the order they are rolled. */
    public List<Section> sections() {
        return switch (kind()) {
            case "shared" -> List.of(Section.SHARED);
            case "casket" -> List.of(Section.MAIN, Section.TERTIARY);
            case "raid" ->
                    List.of(Section.UNIQUES, Section.COMMON, Section.EXTRAS, Section.BOXES);
            default -> List.of(Section.ALWAYS, Section.PREROLL, Section.MAIN, Section.TERTIARY);
        };
    }

    private JsonText.Node array(Section s) {
        JsonText.Node holder = s.parent == null ? root : root.object().get(s.parent);
        if (holder == null || holder.object() == null) return null;
        JsonText.Node a = holder.object().get(s.key);
        return a != null && a.array() != null ? a : null;
    }

    public boolean has(Section s) {
        return array(s) != null;
    }

    /** Whether [e] is a named table: {"name": "Rare", "rate": "8%", "drops": [...]}. */
    public static boolean isTable(Map<String, Object> e) {
        return e.get("drops") instanceof List<?>;
    }

    /** The folder raids' rewards are in, and how a table names one's uniques. */
    public static final String RAIDS = "raids/";

    /** Whether [e] is a raid's uniques: {"table": "raids/Chambers_of_Xeric", "rate": "1/1"}. */
    public static boolean isRaid(Map<String, Object> e) {
        return e.get("table") instanceof String s && s.startsWith(RAIDS);
    }

    /** What the file says of [s] itself ({@code about}); null when it says nothing. */
    public String about(Section s) {
        JsonText.Node holder = s.parent == null ? null : root.object().get(s.parent);
        JsonText.Node a =
                holder == null || holder.object() == null ? null : holder.object().get("about");
        return a == null ? null : String.valueOf(JsonText.plain(a));
    }

    private static boolean isTableNode(JsonText.Node n) {
        JsonText.Node d = n.object() == null ? null : n.object().get("drops");
        return d != null && d.array() != null;
    }

    /** [s]'s list, or with [table] 0 and up, the drops of the named table at that index in it. */
    private JsonText.Node array(Section s, int table) {
        if (table < 0) return array(s);
        JsonText.Node t = element(s, -1, table);
        if (!isTableNode(t)) throw new IllegalArgumentException("No such table");
        return t.object().get("drops");
    }

    /** A section's entries as plain values, in file order; empty when it has none. */
    public List<Map<String, Object>> entries(Section s) {
        return entries(s, -1);
    }

    /** The same for named table [table] of [s] (-1: [s] itself). */
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> entries(Section s, int table) {
        JsonText.Node a = array(s, table);
        List<Map<String, Object>> out = new ArrayList<>();
        if (a == null) return out;
        for (JsonText.Node e : a.array()) {
            Object v = JsonText.plain(e);
            out.add(v instanceof Map<?, ?> ? (Map<String, Object>) v : new LinkedHashMap<>());
        }
        return out;
    }

    /** The main table's rolls (or a casket's range): as written, a number or "2-4". */
    public Object rolls() {
        if (kind().equals("casket")) return top().get("rolls");
        JsonText.Node main = root.object().get("main");
        JsonText.Node r = main == null || main.object() == null ? null : main.object().get("rolls");
        return r == null ? 1 : JsonText.plain(r);
    }

    // --- changing ------------------------------------------------------------------------

    /** Sets the main table's rolls, or a casket's range. */
    public void setRolls(Object value) {
        JsonText.Node holder = kind().equals("casket") ? root : root.object().get("main");
        if (holder == null) throw new IllegalStateException("This file has no main table");
        text = JsonText.set(text, holder, "rolls", JsonText.write(value));
        reparse();
    }

    /** Replaces entry [index] of [s] with [fields], keeping the keys it had in their order. */
    public void setEntry(Section s, int index, Map<String, Object> fields) {
        setEntry(s, -1, index, fields);
    }

    /** The same in named table [table] of [s] (-1: [s] itself). */
    public void setEntry(Section s, int table, int index, Map<String, Object> fields) {
        JsonText.Node e = element(s, table, index);
        text =
                text.substring(0, e.start)
                        + render(fields, blockLike(e), indentOf(e.start))
                        + text.substring(e.end);
        reparse();
    }

    /**
     * Sets [key] of named table [table] of [s] to [value] (null removes it), leaving its drops as
     * they are written.
     */
    public void setTableField(Section s, int table, String key, Object value) {
        JsonText.Node t = element(s, -1, table);
        if (!isTableNode(t)) throw new IllegalArgumentException("No such table");
        text =
                value == null
                        ? JsonText.remove(text, t, key)
                        : JsonText.set(text, t, key, JsonText.write(value));
        reparse();
    }

    /**
     * Inserts an entry at [index] (the end when past it), making the section when the file has
     * none.
     */
    public void insertEntry(Section s, int index, Map<String, Object> fields) {
        insertEntry(s, -1, index, fields);
    }

    /**
     * The same in named table [table] of [s] (-1: [s] itself). A named table goes straight into a
     * section only.
     */
    public void insertEntry(Section s, int table, int index, Map<String, Object> fields) {
        if (table >= 0 && isTable(fields))
            throw new IllegalArgumentException("A table cannot go inside another table");
        JsonText.Node a = array(s, table);
        if (a == null) {
            JsonText.Node holder = s.parent == null ? root : root.object().get(s.parent);
            if (holder == null || holder.object() == null)
                throw new IllegalStateException("This file has no " + s.parent);
            text = JsonText.set(text, holder, s.key, "[]");
            reparse();
            a = array(s);
        }
        List<JsonText.Node> items = a.array();
        if (items.isEmpty()) {
            String base = indentOf(a.start);
            text =
                    text.substring(0, a.start)
                            + "[\n"
                            + base
                            + "  "
                            + render(fields, false, base + "  ")
                            + "\n"
                            + base
                            + "]"
                            + text.substring(a.end);
        } else if (index >= items.size()) {
            JsonText.Node last = items.get(items.size() - 1);
            String entry = render(fields, blockLike(last), indentOf(last.start));
            text =
                    text.substring(0, last.end)
                            + separator(a, last)
                            + entry
                            + text.substring(last.end);
        } else {
            JsonText.Node at = items.get(Math.max(0, index));
            String entry = render(fields, blockLike(at), indentOf(at.start));
            text =
                    text.substring(0, at.start)
                            + entry
                            + separator(a, at)
                            + text.substring(at.start);
        }
        reparse();
    }

    /** Removes entry [index] of [s] with its separator; an emptied section stays, as "[]". */
    public void removeEntry(Section s, int index) {
        removeEntry(s, -1, index);
    }

    /** The same in named table [table] of [s] (-1: [s] itself); an emptied table stays, as "[]". */
    public void removeEntry(Section s, int table, int index) {
        JsonText.Node a = array(s, table);
        List<JsonText.Node> items = a.array();
        JsonText.Node e = element(s, table, index);
        if (items.size() == 1) {
            text = text.substring(0, a.start) + "[]" + text.substring(a.end);
        } else if (index < items.size() - 1) {
            text = text.substring(0, e.start) + text.substring(items.get(index + 1).start);
        } else {
            text = text.substring(0, items.get(index - 1).end) + text.substring(e.end);
        }
        reparse();
    }

    /**
     * Moves entry [from] of [s] to sit before entry [to] of [target] as the lists are now (past the
     * end: last).
     */
    public void moveEntry(Section s, int from, Section target, int to) {
        moveEntry(s, -1, from, target, -1, to);
    }

    /**
     * The same between named tables: [table] and [toTable] are the tables' indexes in their
     * sections, -1 for the section itself. A named table moves only within its own list.
     */
    public void moveEntry(Section s, int table, int from, Section target, int toTable, int to) {
        Map<String, Object> fields = entries(s, table).get(from);
        if (isTable(fields) && (target != s || toTable >= 0))
            throw new IllegalArgumentException("A table moves only up and down its own list");
        if (s == target && table == toTable && to > from) to--;
        // Taking an entry out of the list that holds the tables moves every table after it up one.
        if (s == target && table < 0 && toTable > from) toTable--;
        removeEntry(s, table, from);
        insertEntry(target, toTable, to, fields);
    }

    private JsonText.Node element(Section s, int table, int index) {
        JsonText.Node a = array(s, table);
        if (a == null || index < 0 || index >= a.array().size())
            throw new IllegalArgumentException("No such entry");
        return a.array().get(index);
    }

    /**
     * How the array separates its elements: a new line at the element's indent, or ", " on one
     * line.
     */
    private String separator(JsonText.Node array, JsonText.Node element) {
        boolean ownLine = text.substring(array.start, element.start).contains("\n");
        return ownLine ? ",\n" + indentOf(element.start) : ", ";
    }

    /** The whitespace from the start of the line holding [pos] to its first character. */
    private String indentOf(int pos) {
        int line = text.lastIndexOf('\n', pos - 1) + 1;
        int i = line;
        while (i < text.length() && (text.charAt(i) == ' ' || text.charAt(i) == '\t')) i++;
        return text.substring(line, i);
    }

    private boolean spansLines(JsonText.Node n) {
        return text.substring(n.start, n.end).contains("\n");
    }

    /**
     * Whether an entry beside [n] is written a key a line: as [n] is, unless [n] is a named table,
     * which always spans lines.
     */
    private boolean blockLike(JsonText.Node n) {
        return spansLines(n) && !isTableNode(n);
    }

    /**
     * An entry in the style of the one it replaces or sits beside: on one line as the converter
     * writes them, or a key a line as a hand-written file may have them (bosses/Elvarg.json), at
     * [indent].
     */
    private static String render(Map<String, Object> fields, boolean block, String indent) {
        if (isTable(fields)) return tableText(fields, indent);
        if (!block) return inline(fields);
        StringBuilder sb = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, Object> e : fields.entrySet()) {
            if (e.getValue() == null) continue;
            sb.append(first ? "\n" : ",\n")
                    .append(indent)
                    .append("  ")
                    .append(JsonText.quote(e.getKey()))
                    .append(": ")
                    .append(value(e.getValue()));
            first = false;
        }
        return sb.append("\n").append(indent).append('}').toString();
    }

    /**
     * A named table: its own keys on its first line, then a drop a line, as a main table's drops
     * are written.
     */
    private static String tableText(Map<String, Object> fields, String indent) {
        String head = inline(with(fields, "drops", null));
        List<?> drops = (List<?>) fields.get("drops");
        StringBuilder sb =
                new StringBuilder(head.substring(0, head.length() - 1))
                        .append(head.length() > 2 ? ", " : "")
                        .append("\"drops\": [");
        if (drops.isEmpty()) return sb.append("]}").toString();
        for (int i = 0; i < drops.size(); i++)
            sb.append(i == 0 ? "\n" : ",\n")
                    .append(indent)
                    .append("  ")
                    .append(value(drops.get(i)));
        return sb.append("\n").append(indent).append("]}").toString();
    }

    /** An entry as the converter writes one: {"obj": "coins", "rate": "1/2"}, on one line. */
    public static String inline(Map<String, Object> fields) {
        List<String> keys = new ArrayList<>(fields.keySet());
        StringBuilder sb = new StringBuilder("{");
        boolean first = true;
        for (String k : keys) {
            Object v = fields.get(k);
            if (v == null) continue;
            sb.append(first ? "" : ", ").append(JsonText.quote(k)).append(": ").append(value(v));
            first = false;
        }
        return sb.append('}').toString();
    }

    private static String value(Object v) {
        if (v instanceof Map<?, ?> m) {
            @SuppressWarnings("unchecked")
            Map<String, Object> fields = (Map<String, Object>) m;
            return inline(fields);
        }
        if (v instanceof List<?> l) {
            StringBuilder sb = new StringBuilder("[");
            for (int i = 0; i < l.size(); i++)
                sb.append(i == 0 ? "" : ", ").append(value(l.get(i)));
            return sb.append(']').toString();
        }
        return JsonText.write(v);
    }

    /**
     * [fields] with [key] set to [value] (null removes it); a new key goes where the converter puts
     * it.
     */
    public static Map<String, Object> with(Map<String, Object> fields, String key, Object value) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (value == null) {
            for (Map.Entry<String, Object> e : fields.entrySet())
                if (!e.getKey().equals(key)) out.put(e.getKey(), e.getValue());
            return out;
        }
        if (fields.containsKey(key)) {
            for (Map.Entry<String, Object> e : fields.entrySet())
                out.put(e.getKey(), e.getKey().equals(key) ? value : e.getValue());
            return out;
        }
        int rank = KEY_ORDER.indexOf(key);
        boolean placed = false;
        for (Map.Entry<String, Object> e : fields.entrySet()) {
            int other = KEY_ORDER.indexOf(e.getKey());
            if (!placed && rank >= 0 && (other < 0 || other > rank)) {
                out.put(key, value);
                placed = true;
            }
            out.put(e.getKey(), e.getValue());
        }
        if (!placed) out.put(key, value);
        return out;
    }
}
