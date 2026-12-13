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
 * Which npcs and objects open which shops, for a server that reads that from a file: the
 * Kronos-Ascenda server's {@code data/shop-links.json} (its {@code ShopLinks.kt}, 2026-12-13). A
 * JSON array of entries, one a line:
 *
 * <pre>
 * {"npcs": ["horvik_the_armourer"], "greeting": "Have a look.", "shops": [{"shop": "ascenda_armour"}]}
 * {"locs": ["ascenda_fish_stall"], "npcs": ["market_fish_keeper"], "shops": [{"shop": "market_fish", "name": "Fish Stall"}], "calls": ["Fresh fish!"]}
 * </pre>
 *
 * <p>An entry's npcs open its shops on Trade (the first) and Talk-to (after the greeting); its
 * objects on {@code locOption}, Browse unless set. With more than one shop the server asks which,
 * by each shop's {@code name}. {@code calls} are what a market keeper calls out to passers-by.
 *
 * <p>Read and changed in place like {@link ShopFile}: one value at a time, the rest as written.
 */
public final class ShopLinks {

    public static final String NPCS = "npcs",
            LOCS = "locs",
            LOC_OPTION = "locOption",
            GREETING = "greeting",
            SHOPS = "shops",
            CALLS = "calls",
            COMMENT = "comment";

    /** A shop in an entry's list: its file name, and the name the "Which store?" menu gives it. */
    public static final String SHOP = "shop", NAME = "name";

    /**
     * The option an object opens its shops on when the entry does not say: the market stalls'
     * Browse, the server's default (ShopLinks.kt).
     */
    public static final String DEFAULT_LOC_OPTION = "Browse";

    /** The npc options the server opens shops on: Trade at once, Talk-to after the greeting. */
    public static final String TRADE = "Trade", TALK_TO = "Talk-to";

    /**
     * The order an entry's keys are written in, as the server's file has them (Kronos-Ascenda's
     * data/shop-links.json, 2026-12-13: every entry is npcs, greeting, shops, comment or locs,
     * npcs, greeting, shops, calls, comment).
     */
    private static final List<String> KEY_ORDER =
            List.of(LOCS, LOC_OPTION, NPCS, GREETING, SHOPS, CALLS, COMMENT);

    private String text;
    private boolean crlf;
    private JsonText.Node root;
    private String problem;

    private ShopLinks(String fileText) {
        restore(fileText);
    }

    public static ShopLinks read(Path file) throws IOException {
        return new ShopLinks(Files.readString(file, StandardCharsets.UTF_8));
    }

    public static ShopLinks of(String fileText) {
        return new ShopLinks(fileText);
    }

    public String fileText() {
        return crlf ? text.replace("\n", "\r\n") : text;
    }

    public void restore(String fileText) {
        crlf = JsonArrays.crlf(fileText);
        text = crlf ? fileText.replace("\r\n", "\n") : fileText;
        problem = null;
        try {
            root = JsonText.parse(text);
            if (root.array() == null) problem = "Not a links file: it is not a JSON list";
        } catch (JsonText.Malformed e) {
            root = null;
            problem = "Not valid JSON: " + e.getMessage();
        }
    }

    /** Why the file cannot be edited here, or null when it can. */
    public String problem() {
        return problem;
    }

    // --- reading -------------------------------------------------------------------------

    /** Every entry as plain values, in file order; a non-object entry reads as an empty one. */
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> entries() {
        List<Map<String, Object>> out = new ArrayList<>();
        if (problem != null) return out;
        for (JsonText.Node e : root.array()) {
            Object v = JsonText.plain(e);
            out.add(v instanceof Map<?, ?> ? (Map<String, Object>) v : new LinkedHashMap<>());
        }
        return out;
    }

    /** The shop file names [entry] opens, in its order. */
    public static List<String> shopsOf(Map<String, Object> entry) {
        List<String> out = new ArrayList<>();
        if (entry.get(SHOPS) instanceof List<?> l) {
            for (Object o : l) {
                if (o instanceof Map<?, ?> m && m.get(SHOP) != null)
                    out.add(String.valueOf(m.get(SHOP)));
            }
        }
        return out;
    }

    /** [entry]'s list under [key] as strings (its npcs, locs or calls); empty when it has none. */
    public static List<String> strings(Map<String, Object> entry, String key) {
        List<String> out = new ArrayList<>();
        if (entry.get(key) instanceof List<?> l)
            for (Object o : l) if (o != null) out.add(String.valueOf(o));
        return out;
    }

    // --- changing ------------------------------------------------------------------------

    private void need() {
        if (problem != null) throw new IllegalStateException(problem);
    }

    /**
     * Sets [key] of entry [index] to [value] (null or an empty list removes it), keeping its other
     * keys as written. A new key goes where the server's file has it.
     */
    public void set(int index, String key, Object value) {
        need();
        if (value instanceof List<?> l && l.isEmpty()) value = null;
        JsonText.Node e = element(index);
        Map<String, JsonText.Node> o = e.object();
        String next = value == null || o.containsKey(key) ? null : nextPresent(o, key);
        if (next == null) {
            text = JsonArrays.setKey(text, e, key, value);
        } else {
            int at = e.keyStarts.get(next);
            text =
                    text.substring(0, at)
                            + JsonText.quote(key)
                            + ": "
                            + JsonArrays.inline(value)
                            + ", "
                            + text.substring(at);
        }
        reparse();
    }

    private static String nextPresent(Map<String, JsonText.Node> o, String key) {
        int from = KEY_ORDER.indexOf(key);
        if (from < 0) return null;
        for (String k : KEY_ORDER.subList(from + 1, KEY_ORDER.size()))
            if (o.containsKey(k)) return k;
        return null;
    }

    /** Adds an entry at the end, on a line of its own, its keys in the file's order. */
    public void add(Map<String, Object> fields) {
        need();
        Map<String, Object> ordered = new LinkedHashMap<>();
        for (String k : KEY_ORDER) if (fields.get(k) != null) ordered.put(k, fields.get(k));
        for (Map.Entry<String, Object> f : fields.entrySet())
            ordered.putIfAbsent(f.getKey(), f.getValue());
        text = JsonArrays.insert(text, root, Integer.MAX_VALUE, JsonArrays.inline(ordered));
        reparse();
    }

    /** Removes entry [index] with its separator. */
    public void remove(int index) {
        need();
        element(index);
        text = JsonArrays.remove(text, root, index);
        reparse();
    }

    public int size() {
        return problem != null ? 0 : root.array().size();
    }

    private void reparse() {
        root = JsonText.parse(text);
    }

    private JsonText.Node element(int index) {
        if (index < 0 || index >= root.array().size())
            throw new IllegalArgumentException("No such link");
        JsonText.Node e = root.array().get(index);
        if (e.object() == null)
            throw new IllegalArgumentException("Link " + index + " is not an object");
        return e;
    }
}
