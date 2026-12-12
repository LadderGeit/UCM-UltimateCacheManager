package com.ucm.item;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Format-preserving model for the flat {@code key = value} item TOMLs.
 *
 * <p>Same contract as the widget and region models: the file is held as raw lines and edits replace
 * only the lines they mean to, so untouched keys round-trip byte-identically.
 *
 * <p>Item files differ from the others in one way that matters - a value may span several lines:
 *
 * <pre>
 * interface_options = [
 *     "Open",
 *     "",
 * ]
 * </pre>
 *
 * so a key occupies a <em>span</em> of lines, not one line. Everything here is span-based for that
 * reason.
 */
public final class ItemToml {

    private static final Pattern KEY = Pattern.compile("^([a-zA-Z_][a-zA-Z0-9_]*)\\s*=\\s*(.*)$");

    private final List<String> lines = new ArrayList<>();

    /** True when the source ended with a newline, so serialising can restore it. */
    private boolean trailingNewline;

    public static ItemToml parse(String text) {
        ItemToml f = new ItemToml();
        if (text == null) text = "";
        f.trailingNewline = text.endsWith("\n");
        String body = f.trailingNewline ? text.substring(0, text.length() - 1) : text;
        if (!body.isEmpty()) {
            for (String line : body.split("\n", -1)) f.lines.add(line);
        }
        return f;
    }

    public String serialize() {
        String out = String.join("\n", lines);
        return trailingNewline ? out + "\n" : out;
    }

    /** Keys present, in file order. */
    public Set<String> keys() {
        Set<String> out = new LinkedHashSet<>();
        for (int i = 0; i < lines.size(); i++) {
            Matcher m = KEY.matcher(lines.get(i));
            if (m.matches()) out.add(m.group(1));
        }
        return out;
    }

    // --- spans --------------------------------------------------------------

    /** Line range {@code [start, endExclusive)} occupied by a key, or null. */
    private int[] span(String key) {
        for (int i = 0; i < lines.size(); i++) {
            Matcher m = KEY.matcher(lines.get(i));
            if (!m.matches() || !m.group(1).equals(key)) continue;

            String value = m.group(2);
            int open = count(value, '[') - count(value, ']');
            int end = i + 1;
            while (open > 0 && end < lines.size()) {
                open += count(lines.get(end), '[') - count(lines.get(end), ']');
                end++;
            }
            return new int[] {i, end};
        }
        return null;
    }

    private static int count(String s, char c) {
        int n = 0;
        boolean inString = false;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '"' && (i == 0 || s.charAt(i - 1) != '\\')) inString = !inString;
            else if (!inString && ch == c) n++;
            else if (!inString && ch == '#') break; // comment
        }
        return n;
    }

    public boolean has(String key) {
        return span(key) != null;
    }

    /** Raw value text; multi-line values come back joined with newlines. */
    public String getRaw(String key) {
        int[] s = span(key);
        if (s == null) return null;
        Matcher m = KEY.matcher(lines.get(s[0]));
        m.matches();
        StringBuilder sb = new StringBuilder(m.group(2));
        for (int i = s[0] + 1; i < s[1]; i++) sb.append('\n').append(lines.get(i));
        return sb.toString();
    }

    /** Replaces a key's value, appending the key at the end if absent. */
    public void setRaw(String key, String rawValue) {
        List<String> replacement = new ArrayList<>();
        String[] valueLines = rawValue.split("\n", -1);
        replacement.add(key + " = " + valueLines[0]);
        for (int i = 1; i < valueLines.length; i++) replacement.add(valueLines[i]);

        int[] s = span(key);
        if (s == null) {
            lines.addAll(replacement);
            return;
        }
        List<String> tail = new ArrayList<>(lines.subList(s[1], lines.size()));
        while (lines.size() > s[0]) lines.remove(lines.size() - 1);
        lines.addAll(replacement);
        lines.addAll(tail);
    }

    public void removeKey(String key) {
        int[] s = span(key);
        if (s == null) return;
        for (int i = s[1] - 1; i >= s[0]; i--) lines.remove(i);
    }

    // --- typed helpers ------------------------------------------------------

    public Integer getInt(String key) {
        String v = getRaw(key);
        if (v == null) return null;
        try {
            return Integer.parseInt(v.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    public Boolean getBool(String key) {
        String v = getRaw(key);
        return v == null ? null : v.trim().equals("true");
    }

    public String getString(String key) {
        String v = getRaw(key);
        if (v == null) return null;
        v = v.trim();
        return v.length() >= 2 && v.startsWith("\"") && v.endsWith("\"")
                ? v.substring(1, v.length() - 1)
                : v;
    }

    /**
     * {@code replace_color = [[22410, 22416], ...]} as {from, to} pairs. Also covers {@code
     * replace_texture}, which uses the same shape.
     */
    public List<int[]> getPairs(String key) {
        List<int[]> out = new ArrayList<>();
        String v = getRaw(key);
        if (v == null) return out;
        Matcher m = Pattern.compile("\\[\\s*(-?\\d+)\\s*,\\s*(-?\\d+)\\s*\\]").matcher(v);
        while (m.find()) {
            out.add(new int[] {Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2))});
        }
        return out;
    }

    /** Renders pairs back in the dumper's style: {@code [[a, b], [c, d]]}. */
    public static String formatPairs(List<int[]> pairs) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < pairs.size(); i++) {
            if (i > 0) sb.append(", ");
            sb.append('[').append(pairs.get(i)[0]).append(", ").append(pairs.get(i)[1]).append(']');
        }
        return sb.append(']').toString();
    }
}
