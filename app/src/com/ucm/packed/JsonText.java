package com.ucm.packed;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * JSON read with where each value sits in the text, so one value can be changed and the rest of a
 * hand-written file kept exactly as it was: its order, its spacing, its comment fields. Only what
 * UCM's writers need: parse, find, and splice a value or a new key into an object.
 */
public final class JsonText {

    private static final String TRUE = "true", FALSE = "false", NULL = "null";

    /** A unicode escape is four hex digits. */
    private static final int UNICODE_DIGITS = 4, HEX = 16;

    /** A value and the span of text it was read from, [start, end). */
    public static final class Node {
        public final Object
                value; // String, Long/Double, Boolean, null, List<Node> or Map<String, Node>
        public final int start;
        public final int end;

        /** For an object: where each key's name starts, for inserting beside it. */
        final Map<String, Integer> keyStarts;

        Node(Object value, int start, int end, Map<String, Integer> keyStarts) {
            this.value = value;
            this.start = start;
            this.end = end;
            this.keyStarts = keyStarts;
        }

        @SuppressWarnings("unchecked")
        public Map<String, Node> object() {
            return value instanceof Map<?, ?> m ? (Map<String, Node>) m : null;
        }

        @SuppressWarnings("unchecked")
        public List<Node> array() {
            return value instanceof List<?> l ? (List<Node>) l : null;
        }

        public Integer integer() {
            return value instanceof Long l
                    ? (Integer) l.intValue()
                    : value instanceof Double d && d == Math.rint(d)
                            ? (Integer) d.intValue()
                            : null;
        }

        public String string() {
            return value instanceof String s ? s : null;
        }
    }

    public static final class Malformed extends RuntimeException {
        Malformed(String message) {
            super(message);
        }
    }

    private final String text;
    private int p;

    private JsonText(String text) {
        this.text = text;
    }

    public static Node parse(String text) {
        JsonText j = new JsonText(text);
        j.space();
        Node n = j.value();
        j.space();
        if (j.p != text.length()) throw j.error("text after the end");
        return n;
    }

    private Malformed error(String what) {
        int line = 1;
        for (int i = 0; i < p && i < text.length(); i++) if (text.charAt(i) == '\n') line++;
        return new Malformed(what + " at line " + line);
    }

    private void space() {
        while (p < text.length() && Character.isWhitespace(text.charAt(p))) p++;
    }

    private Node value() {
        if (p >= text.length()) throw error("unexpected end");
        char c = text.charAt(p);
        int start = p;
        if (c == '{') {
            p++;
            Map<String, Node> out = new LinkedHashMap<>();
            Map<String, Integer> keys = new LinkedHashMap<>();
            space();
            if (peek('}')) return new Node(out, start, ++p, keys);
            while (true) {
                space();
                int keyStart = p;
                if (!peek('"')) throw error("a key");
                String key = string();
                space();
                expect(':');
                space();
                out.put(key, value());
                keys.put(key, keyStart);
                space();
                if (peek(',')) {
                    p++;
                    continue;
                }
                expect('}');
                return new Node(out, start, p, keys);
            }
        }
        if (c == '[') {
            p++;
            List<Node> out = new ArrayList<>();
            space();
            if (peek(']')) return new Node(out, start, ++p, null);
            while (true) {
                space();
                out.add(value());
                space();
                if (peek(',')) {
                    p++;
                    continue;
                }
                expect(']');
                return new Node(out, start, p, null);
            }
        }
        if (c == '"') return new Node(string(), start, p, null);
        if (text.startsWith(TRUE, p)) {
            p += TRUE.length();
            return new Node(Boolean.TRUE, start, p, null);
        }
        if (text.startsWith(FALSE, p)) {
            p += FALSE.length();
            return new Node(Boolean.FALSE, start, p, null);
        }
        if (text.startsWith(NULL, p)) {
            p += NULL.length();
            return new Node(null, start, p, null);
        }
        while (p < text.length() && "+-0123456789.eE".indexOf(text.charAt(p)) >= 0) p++;
        String num = text.substring(start, p);
        if (num.isEmpty()) throw error("a value");
        try {
            return new Node(
                    num.matches("-?\\d+")
                            ? (Object) Long.parseLong(num)
                            : (Object) Double.parseDouble(num),
                    start,
                    p,
                    null);
        } catch (NumberFormatException e) {
            throw error("a number");
        }
    }

    private boolean peek(char c) {
        return p < text.length() && text.charAt(p) == c;
    }

    private void expect(char c) {
        if (!peek(c)) throw error("'" + c + "'");
        p++;
    }

    private String string() {
        expect('"');
        StringBuilder out = new StringBuilder();
        while (p < text.length()) {
            char c = text.charAt(p++);
            if (c == '"') return out.toString();
            if (c != '\\') {
                out.append(c);
                continue;
            }
            char e = text.charAt(p++);
            switch (e) {
                case 'n' -> out.append('\n');
                case 't' -> out.append('\t');
                case 'r' -> out.append('\r');
                case 'b' -> out.append('\b');
                case 'f' -> out.append('\f');
                case 'u' -> {
                    out.append((char) Integer.parseInt(text.substring(p, p + UNICODE_DIGITS), HEX));
                    p += UNICODE_DIGITS;
                }
                default -> out.append(e);
            }
        }
        throw error("an unterminated string");
    }

    /**
     * A node as plain values: Integer for whole numbers (Long past an int), Double, LinkedHashMap
     * and ArrayList.
     */
    public static Object plain(Node n) {
        if (n.object() != null) {
            Map<String, Object> m = new LinkedHashMap<>();
            for (Map.Entry<String, Node> e : n.object().entrySet())
                m.put(e.getKey(), plain(e.getValue()));
            return m;
        }
        if (n.array() != null) {
            List<Object> l = new ArrayList<>();
            for (Node c : n.array()) l.add(plain(c));
            return l;
        }
        Integer i = n.integer();
        return i != null ? i : n.value;
    }

    // --- writing ------------------------------------------------------------------------------

    /**
     * [v] as JSON text: String, Integer/Long, Boolean, null, List, Map; nested containers on one
     * line.
     */
    public static String write(Object v) {
        if (v == null) return "null";
        if (v instanceof String s) return quote(s);
        if (v instanceof Number || v instanceof Boolean) return String.valueOf(v);
        if (v instanceof List<?> l) {
            StringBuilder sb = new StringBuilder("[");
            for (int i = 0; i < l.size(); i++)
                sb.append(i == 0 ? "" : ", ").append(write(l.get(i)));
            return sb.append(']').toString();
        }
        if (v instanceof Map<?, ?> m) {
            StringBuilder sb = new StringBuilder("{ ");
            boolean first = true;
            for (Map.Entry<?, ?> e : m.entrySet()) {
                sb.append(first ? "" : ", ")
                        .append(quote(String.valueOf(e.getKey())))
                        .append(": ")
                        .append(write(e.getValue()));
                first = false;
            }
            return sb.append(m.isEmpty() ? "}" : " }").toString();
        }
        throw new IllegalArgumentException("Not JSON: " + v);
    }

    public static String quote(String s) {
        StringBuilder sb = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\t' -> sb.append("\\t");
                case '\r' -> sb.append("\\r");
                default -> {
                    if (c < ' ') sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);
                }
            }
        }
        return sb.append('"').toString();
    }

    /**
     * [text] with [object]'s [key] set to [jsonValue]: its value replaced where the key is, or a
     * new key appended after the object's last one, written in the layout of that last key (same
     * line or a new line with its indent).
     */
    public static String set(String text, Node object, String key, String jsonValue) {
        Node existing = object.object().get(key);
        if (existing != null)
            return text.substring(0, existing.start) + jsonValue + text.substring(existing.end);
        Map<String, Node> fields = object.object();
        String entry = quote(key) + ": " + jsonValue;
        if (fields.isEmpty())
            return text.substring(0, object.start + 1)
                    + " "
                    + entry
                    + " "
                    + text.substring(object.end - 1);
        String lastKey = null;
        for (String k : fields.keySet()) lastKey = k;
        Node last = fields.get(lastKey);
        int lastKeyStart = object.keyStarts.get(lastKey);
        // The separator the file uses before its last key: from the comma (or the brace) up to that
        // key.
        int before = lastKeyStart - 1;
        while (before > object.start && Character.isWhitespace(text.charAt(before))) before--;
        String gap = text.substring(before + 1, lastKeyStart);
        return text.substring(0, last.end) + "," + gap + entry + text.substring(last.end);
    }

    /**
     * [text] without [object]'s [key]: the key, its value and the comma that joined it to its
     * neighbour go; everything else is left as it was. [text] itself when there is no such key.
     */
    public static String remove(String text, Node object, String key) {
        Node value = object.object().get(key);
        if (value == null) return text;
        List<String> keys = new ArrayList<>(object.object().keySet());
        int at = keys.indexOf(key);
        int keyStart = object.keyStarts.get(key);
        if (keys.size() == 1) {
            // The only key: the object keeps its braces and the space or line break inside them.
            return text.substring(0, keyStart)
                    + text.substring(value.end).replaceFirst("^\\s*", "");
        }
        if (at < keys.size() - 1) {
            // Up to the next key, which then sits where this one did.
            return text.substring(0, keyStart)
                    + text.substring(object.keyStarts.get(keys.get(at + 1)));
        }
        // The last key: from the end of the value before it, so its comma goes too.
        Node previous = object.object().get(keys.get(at - 1));
        return text.substring(0, previous.end) + text.substring(value.end);
    }

    /**
     * [text], a JSON array, with [entry] (already JSON) after its last element, on a line of its
     * own at that element's indent; an empty array gets it on a line of two spaces. Everything else
     * in the file is left as it was.
     */
    public static String append(String text, String entry) {
        Node array = parse(text);
        List<Node> items = array.array();
        if (items == null) throw new Malformed("not a JSON array");
        if (items.isEmpty())
            return text.substring(0, array.start)
                    + "[\n  "
                    + entry
                    + "\n]"
                    + text.substring(array.end);
        Node last = items.get(items.size() - 1);
        int line = text.lastIndexOf('\n', last.start - 1) + 1;
        int i = line;
        while (i < text.length() && (text.charAt(i) == ' ' || text.charAt(i) == '\t')) i++;
        return text.substring(0, last.end)
                + ",\n"
                + text.substring(line, i)
                + entry
                + text.substring(last.end);
    }
}
