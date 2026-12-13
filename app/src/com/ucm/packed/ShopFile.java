package com.ucm.packed;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One shop file, read and changed in place: a JSON object with a {@code title}, the {@code
 * currency} it is paid in, a {@code currencyLabel} and its {@code items}, each an item ({@code
 * item} by symbol name, or {@code id}) with a {@code price} and the {@code stock} shown.
 *
 * <p>That is the Kronos-Ascenda server's format (its {@code ShopSystem.kt}, read 2026-12-13): a
 * currency of {@code varbit:<name>} is points held in a varbit (Slayer points), {@code saved:<key>}
 * points saved with the account, anything else an item's symbol name. Many servers keep shops as
 * JSON much like it, so nothing here depends on that server: a key UCM does not know (an item's
 * {@code comment} or {@code name}, a shop's {@code comment}) is kept exactly as written, and an
 * edit changes one value and nothing around it.
 *
 * <p>Every item is one object on one line in the files seen (46 of 46); an added one is written the
 * same way, with the keys its neighbours have. The files are CRLF in a Windows checkout, read as LF
 * and written back as they came.
 */
public final class ShopFile {

    public static final String TITLE = "title",
            CURRENCY = "currency",
            CURRENCY_LABEL = "currencyLabel",
            COMMENT = "comment",
            ITEMS = "items";

    /**
     * An item's keys. {@code name} and {@code comment} are notes for people; the server reads
     * neither.
     */
    public static final String ITEM = "item",
            ID = "id",
            NAME = "name",
            PRICE = "price",
            STOCK = "stock";

    /** The currency prefixes for points rather than an item, as the server reads them. */
    public static final String VARBIT = "varbit:", SAVED = "saved:";

    /** The currency a new shop starts with: coins, the item most shops take. */
    public static final String COINS = "coins";

    /** The keys a shop's top level needs, in the order a new file writes them. */
    private static final List<String> TOP_ORDER =
            List.of(TITLE, CURRENCY, CURRENCY_LABEL, COMMENT, ITEMS);

    public final String name;
    private String text;
    private boolean crlf;
    private JsonText.Node root;

    /** Why the file cannot be edited (not a shop as UCM reads one), or null. */
    private String problem;

    private ShopFile(String name, String fileText) {
        this.name = name;
        restore(fileText);
    }

    public static ShopFile read(Path file, String name) throws IOException {
        return new ShopFile(name, Files.readString(file, StandardCharsets.UTF_8));
    }

    public static ShopFile of(String name, String fileText) {
        return new ShopFile(name, fileText);
    }

    /**
     * A new shop's file, as the server's own are written: the top keys a line each and an empty
     * item list, which the first item opens onto lines of their own. [crlf] as the files beside it.
     */
    public static ShopFile create(
            String name, String title, String currency, String currencyLabel, boolean crlf) {
        String nl = crlf ? "\r\n" : "\n";
        String text =
                "{"
                        + nl
                        + "  "
                        + JsonText.quote(TITLE)
                        + ": "
                        + JsonText.quote(title)
                        + ","
                        + nl
                        + "  "
                        + JsonText.quote(CURRENCY)
                        + ": "
                        + JsonText.quote(currency)
                        + ","
                        + nl
                        + "  "
                        + JsonText.quote(CURRENCY_LABEL)
                        + ": "
                        + JsonText.quote(currencyLabel)
                        + ","
                        + nl
                        + "  "
                        + JsonText.quote(ITEMS)
                        + ": []"
                        + nl
                        + "}"
                        + nl;
        return new ShopFile(name, text);
    }

    /** The file as it would be written: with the line endings it came with. */
    public String fileText() {
        return crlf ? text.replace("\n", "\r\n") : text;
    }

    /** Whether the file is CRLF, so a new one beside it can be written the same way. */
    public boolean crlf() {
        return crlf;
    }

    /** Replaces the whole text (undo, redo). */
    public void restore(String fileText) {
        crlf = JsonArrays.crlf(fileText);
        text = crlf ? fileText.replace("\r\n", "\n") : fileText;
        reparse();
    }

    private void reparse() {
        problem = null;
        try {
            root = JsonText.parse(text);
        } catch (JsonText.Malformed e) {
            root = null;
            problem = "Not valid JSON: " + e.getMessage();
            return;
        }
        if (root.object() == null) {
            problem = "Not a shop: the file is not a JSON object";
        } else if (items() == null) {
            problem = "Not a shop: it has no \"" + ITEMS + "\" list";
        }
    }

    /** Why this file cannot be edited here, or null when it can. */
    public String problem() {
        return problem;
    }

    // --- reading -------------------------------------------------------------------------

    private JsonText.Node items() {
        JsonText.Node a = root == null || root.object() == null ? null : root.object().get(ITEMS);
        return a != null && a.array() != null ? a : null;
    }

    /** A top-level value as written (a string, a number), or null. */
    public Object top(String key) {
        JsonText.Node n = root == null || root.object() == null ? null : root.object().get(key);
        return n == null ? null : JsonText.plain(n);
    }

    /** A top-level value as text, or null when it is not there. */
    public String topText(String key) {
        Object v = top(key);
        return v == null ? null : String.valueOf(v);
    }

    /** The items as plain values, in file order; a non-object entry reads as an empty one. */
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> entries() {
        List<Map<String, Object>> out = new ArrayList<>();
        JsonText.Node a = items();
        if (a == null) return out;
        for (JsonText.Node e : a.array()) {
            Object v = JsonText.plain(e);
            out.add(v instanceof Map<?, ?> ? (Map<String, Object>) v : new LinkedHashMap<>());
        }
        return out;
    }

    public int size() {
        JsonText.Node a = items();
        return a == null ? 0 : a.array().size();
    }

    // --- changing ------------------------------------------------------------------------

    private void need() {
        if (problem != null) throw new IllegalStateException(problem);
    }

    /**
     * Sets top-level [key] to [value] (null removes it). A key the file lacks goes where the
     * server's files have it: before the items, so the list stays last.
     */
    public void setTop(String key, Object value) {
        need();
        Map<String, JsonText.Node> o = root.object();
        String next = value == null || o.containsKey(key) ? null : nextPresent(key);
        if (next == null) {
            text = JsonArrays.setKey(text, root, key, value);
            reparse();
            return;
        }
        // Before [next], separated from it the way [next] is from what comes before it: a line
        // break and its indent in the server's files, a space in a one-line object.
        int at = root.keyStarts.get(next);
        int before = at - 1;
        while (before > root.start && Character.isWhitespace(text.charAt(before))) before--;
        String gap = text.substring(before + 1, at);
        text =
                text.substring(0, at)
                        + JsonText.quote(key)
                        + ": "
                        + JsonArrays.inline(value)
                        + ","
                        + gap
                        + text.substring(at);
        reparse();
    }

    /** The first key after [key] in {@link #TOP_ORDER} that the file has, or null. */
    private String nextPresent(String key) {
        int from = TOP_ORDER.indexOf(key);
        if (from < 0) return null;
        for (String k : TOP_ORDER.subList(from + 1, TOP_ORDER.size()))
            if (root.object().containsKey(k)) return k;
        return null;
    }

    /**
     * Sets [key] of item [index] to [value] (null removes it), leaving its other keys as written.
     */
    public void setItem(int index, String key, Object value) {
        need();
        text = JsonArrays.setKey(text, element(index), key, value);
        reparse();
    }

    /** Inserts an item at [index] (the end when past it), written on one line. */
    public void insertItem(int index, Map<String, Object> fields) {
        need();
        text = JsonArrays.insert(text, items(), index, JsonArrays.inline(fields));
        reparse();
    }

    /** Removes item [index] with its separator; an emptied list stays, as "[]". */
    public void removeItem(int index) {
        need();
        text = JsonArrays.remove(text, items(), index);
        reparse();
    }

    /**
     * Moves item [from] to sit before item [to] as the list is now (past the end: last), keeping
     * its text exactly as written.
     */
    public void moveItem(int from, int to) {
        need();
        JsonText.Node e = element(from);
        String entry = text.substring(e.start, e.end);
        if (to > from) to--;
        text = JsonArrays.remove(text, items(), from);
        reparse();
        text = JsonArrays.insert(text, items(), to, entry);
        reparse();
    }

    private JsonText.Node element(int index) {
        JsonText.Node a = items();
        if (a == null || index < 0 || index >= a.array().size())
            throw new IllegalArgumentException("No such item");
        JsonText.Node e = a.array().get(index);
        if (e.object() == null)
            throw new IllegalArgumentException("Item " + index + " is not an object");
        return e;
    }

    /**
     * A new item's fields, in the order and with the notes its neighbours use: by symbol name when
     * it has one, else by id; a {@code comment} or {@code name} with the item's name when the last
     * item has one.
     */
    public Map<String, Object> newItem(
            String symbol, int id, String itemName, int price, int stock) {
        List<Map<String, Object>> all = entries();
        Map<String, Object> last = all.isEmpty() ? Map.of() : all.get(all.size() - 1);
        Map<String, Object> out = new LinkedHashMap<>();
        if (symbol != null) out.put(ITEM, symbol);
        else out.put(ID, id);
        if (last.containsKey(NAME) && itemName != null) out.put(NAME, itemName);
        out.put(PRICE, price);
        out.put(STOCK, stock);
        if (last.containsKey(COMMENT) && itemName != null) out.put(COMMENT, itemName);
        return out;
    }
}
