package com.ucm.item;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The item TOML keys the editor exposes, grouped the way someone actually thinks about an item
 * rather than the order they happen to sit in the file.
 *
 * <p>A key that is absent from a file stays absent until someone asks for it - writing defaults for
 * keys the dumper omitted would change the file for no reason. An absent key is still listed in its
 * group though, as a row with a Set button rather than an editor, so it can be found where someone
 * would look for it. This list is curated and short, so showing the unset ones costs a few dimmed
 * rows rather than burying the file in every key the format allows.
 */
public final class ItemFields {

    public enum Kind {
        INT,
        BOOL,
        TEXT
    }

    public static final class Field {
        public final String key;
        public final String label;
        public final Kind kind;
        public final String group;
        public final String hint;

        Field(String group, String key, String label, Kind kind, String hint) {
            this.group = group;
            this.key = key;
            this.label = label;
            this.kind = kind;
            this.hint = hint;
        }
    }

    private ItemFields() {}

    public static final List<Field> ALL =
            List.of(
                    new Field("Identity", "name", "Name", Kind.TEXT, "Shown in game and in menus"),
                    new Field("Identity", "cost", "Cost", Kind.INT, "Base value in coins"),
                    new Field(
                            "Identity",
                            "is_tradeable",
                            "Tradeable",
                            Kind.BOOL,
                            "Whether players may trade it"),
                    new Field(
                            "Identity",
                            "stackable",
                            "Stackable",
                            Kind.BOOL,
                            "1 when the item stacks"),
                    new Field("Identity", "members", "Members", Kind.BOOL, "Members-only flag"),
                    new Field(
                            "Icon",
                            "inventory_model",
                            "Model",
                            Kind.INT,
                            "Model drawn for the icon"),
                    new Field(
                            "Icon",
                            "zoom2d",
                            "Zoom",
                            Kind.INT,
                            "Camera distance; larger is smaller"),
                    new Field("Icon", "xan2d", "Rotation X", Kind.INT, "0-2047"),
                    new Field("Icon", "yan2d", "Rotation Y", Kind.INT, "0-2047"),
                    new Field("Icon", "zan2d", "Rotation Z", Kind.INT, "0-2047"),
                    new Field(
                            "Icon",
                            "x_offset2d",
                            "Offset X",
                            Kind.INT,
                            "Shifts the icon in its slot"),
                    new Field(
                            "Icon",
                            "y_offset2d",
                            "Offset Y",
                            Kind.INT,
                            "Shifts the icon in its slot"),
                    new Field(
                            "Worn",
                            "male_model_0",
                            "Male model",
                            Kind.INT,
                            "Model worn by male players"),
                    new Field(
                            "Worn", "male_offset", "Male offset", Kind.INT, "Vertical adjustment"),
                    new Field(
                            "Worn",
                            "female_model_0",
                            "Female model",
                            Kind.INT,
                            "Model worn by female players"),
                    new Field(
                            "Worn",
                            "female_offset",
                            "Female offset",
                            Kind.INT,
                            "Vertical adjustment"));

    /** Group names in display order. */
    public static final List<String> GROUPS = List.of("Identity", "Icon", "Worn");

    public static Field byKey(String key) {
        for (Field f : ALL) if (f.key.equals(key)) return f;
        return null;
    }

    /** A sensible starting value when a key is added to a file that lacked it. */
    public static String defaultRaw(Field field) {
        return switch (field.kind) {
            case TEXT -> "\"\"";
            case BOOL -> "true";
            case INT -> "0";
        };
    }

    // --- params -------------------------------------------------------------

    private static final Pattern PARAM =
            Pattern.compile("(\\d+)\\s*=\\s*(\"(?:[^\"\\\\]|\\\\.)*\"|[^,}]+)");

    /**
     * {@code params = { 23 = "int(85)", 434 = "int(4)" }} as an ordered map of id to raw value.
     * Values keep their original form - the dump wraps them as {@code int(n)} or {@code str(...)}
     * and that wrapper is meaningful.
     */
    public static Map<String, String> parseParams(String raw) {
        Map<String, String> out = new LinkedHashMap<>();
        if (raw == null) return out;
        Matcher m = PARAM.matcher(raw);
        while (m.find()) out.put(m.group(1), m.group(2).trim());
        return out;
    }

    public static String formatParams(Map<String, String> params) {
        if (params.isEmpty()) return "{ }";
        List<String> parts = new ArrayList<>();
        for (Map.Entry<String, String> e : params.entrySet()) {
            parts.add(e.getKey() + " = " + e.getValue());
        }
        return "{ " + String.join(", ", parts) + " }";
    }

    /**
     * A param's value with its wrapper taken off, for showing.
     *
     * <p>Params are stored as {@code 1 = "int(82)"}. The quotes and the type are the file's
     * business, not the reader's: a column of {@code "int(82)"} is four characters of noise around
     * every number, and the numbers are the only part anyone is scanning. So the editor shows
     * {@code 82} and puts the wrapper back on the way out - see {@link #paramRewrap}.
     */
    public static String paramInner(String raw) {
        if (raw == null) return "";
        String v = raw.trim();
        if (v.length() >= 2 && v.startsWith("\"") && v.endsWith("\"")) {
            v = v.substring(1, v.length() - 1);
        }
        int open = v.indexOf('(');
        if (open > 0 && v.endsWith(")")) {
            return v.substring(open + 1, v.length() - 1);
        }
        return v;
    }

    /**
     * Puts back exactly the wrapper {@code raw} came with, around a new value.
     *
     * <p>Rebuilt from the original rather than guessed at, so an {@code str} param stays a string
     * even when someone types digits into it. A param that never had a wrapper does not gain one.
     */
    public static String paramRewrap(String raw, String inner) {
        if (raw == null) return inner;
        String v = raw.trim();
        boolean quoted = v.length() >= 2 && v.startsWith("\"") && v.endsWith("\"");
        String body = quoted ? v.substring(1, v.length() - 1) : v;
        int open = body.indexOf('(');
        if (open > 0 && body.endsWith(")")) {
            body = body.substring(0, open + 1) + inner + ")";
        } else {
            body = inner;
        }
        return quoted ? "\"" + body + "\"" : body;
    }
}
