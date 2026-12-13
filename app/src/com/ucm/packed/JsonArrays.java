package com.ucm.packed;

import java.util.List;
import java.util.Map;

/**
 * Elements of a JSON array changed in a hand-written file without touching anything else: an
 * element goes in, comes out or is replaced, written in the style of its neighbours (one line each,
 * or after one another on a line) at their indent. The shop files and the shop links file keep an
 * entry a line, as people and the server's own converters write them.
 *
 * <p>Works on text with LF line endings; the file classes turn CRLF files into LF and back.
 */
public final class JsonArrays {

    private JsonArrays() {}

    /**
     * [text] with [entry] (already JSON) put in [array] before element [index], or after the last
     * when [index] is past it. An empty array opens onto lines of its own, its element one indent
     * further in than the line the array starts on.
     */
    public static String insert(String text, JsonText.Node array, int index, String entry) {
        List<JsonText.Node> items = array.array();
        if (items.isEmpty()) {
            String base = indentOf(text, array.start);
            return text.substring(0, array.start)
                    + "[\n"
                    + base
                    + "  "
                    + entry
                    + "\n"
                    + base
                    + "]"
                    + text.substring(array.end);
        }
        if (index >= items.size()) {
            JsonText.Node last = items.get(items.size() - 1);
            return text.substring(0, last.end)
                    + separator(text, array, last)
                    + entry
                    + text.substring(last.end);
        }
        JsonText.Node at = items.get(Math.max(0, index));
        return text.substring(0, at.start)
                + entry
                + separator(text, array, at)
                + text.substring(at.start);
    }

    /** [text] without element [index] of [array] and its separator; an emptied array is "[]". */
    public static String remove(String text, JsonText.Node array, int index) {
        List<JsonText.Node> items = array.array();
        if (index < 0 || index >= items.size()) throw new IllegalArgumentException("No such entry");
        JsonText.Node e = items.get(index);
        if (items.size() == 1)
            return text.substring(0, array.start) + "[]" + text.substring(array.end);
        if (index < items.size() - 1)
            return text.substring(0, e.start) + text.substring(items.get(index + 1).start);
        return text.substring(0, items.get(index - 1).end) + text.substring(e.end);
    }

    /** [text] with [element] replaced by [entry] (already JSON). */
    public static String replace(String text, JsonText.Node element, String entry) {
        return text.substring(0, element.start) + entry + text.substring(element.end);
    }

    /**
     * [text] with [object]'s [key] set to [value] as {@link #inline} writes it, or gone for null.
     */
    public static String setKey(String text, JsonText.Node object, String key, Object value) {
        return value == null
                ? JsonText.remove(text, object, key)
                : JsonText.set(text, object, key, inline(value));
    }

    /**
     * How [array] separates its elements: a new line at [element]'s indent, or ", " on one line.
     */
    private static String separator(String text, JsonText.Node array, JsonText.Node element) {
        boolean ownLine = text.substring(array.start, element.start).contains("\n");
        return ownLine ? ",\n" + indentOf(text, element.start) : ", ";
    }

    /** The whitespace from the start of the line holding [pos] to its first character. */
    public static String indentOf(String text, int pos) {
        int line = text.lastIndexOf('\n', pos - 1) + 1;
        int i = line;
        while (i < text.length() && (text.charAt(i) == ' ' || text.charAt(i) == '\t')) i++;
        return text.substring(line, i);
    }

    /**
     * A value as these files write one: an object on one line with no space inside its braces
     * ({@code {"item": "coins", "price": 1}}), a list as {@code ["a", "b"]}. Null fields are left
     * out.
     */
    public static String inline(Object v) {
        if (v instanceof Map<?, ?> m) {
            StringBuilder sb = new StringBuilder("{");
            boolean first = true;
            for (Map.Entry<?, ?> e : m.entrySet()) {
                if (e.getValue() == null) continue;
                sb.append(first ? "" : ", ")
                        .append(JsonText.quote(String.valueOf(e.getKey())))
                        .append(": ")
                        .append(inline(e.getValue()));
                first = false;
            }
            return sb.append('}').toString();
        }
        if (v instanceof List<?> l) {
            StringBuilder sb = new StringBuilder("[");
            for (int i = 0; i < l.size(); i++)
                sb.append(i == 0 ? "" : ", ").append(inline(l.get(i)));
            return sb.append(']').toString();
        }
        return JsonText.write(v);
    }

    /** Whether [text] is a CRLF file: every line break a CRLF. */
    public static boolean crlf(String text) {
        return text.contains("\r\n") && text.replace("\r\n", "").indexOf('\n') < 0;
    }
}
