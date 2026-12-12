package com.ucm.packed;

import com.ucm.cache.CacheBytes;

import net.runelite.cache.definitions.InterfaceDefinition;
import net.runelite.cache.definitions.loaders.InterfaceLoader;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Interfaces as TOML, both ways, in the layout a server's {@code customs/interfaces} takes (its
 * {@code TomlInterfaces.kt}, read 2026-11-28), which is the layout UCM's Interface Editor reads and
 * writes.
 *
 * <p>{@link #encode} is the server's encoder, ported: a file that encodes here is one the server
 * packs, and one that does not names the component and the reason, as the server would at startup.
 * It takes Layer, Rectangle, Text and Sprite components, one kind each, in revision 241's "if3"
 * format, with component ids running 0 up without gaps.
 *
 * <p>{@link #decode} turns a cache's interface into that TOML for the packed view. Its if3
 * components are written so that {@link #encode} gives back the cache's bytes exactly, for the
 * kinds the server takes; Model and Line components are written in the dump's own fields, for
 * drawing; the few old-style "if1" components (62 of revision 241's 980 interfaces have some) are
 * written as the dump writes cs1 components, read with RuneLite's loader. The server takes neither,
 * so an interface with them can be looked at and not copied as it is.
 */
public final class InterfaceToml {

    /** The client scripts' "the component that ran this" argument ({@code event_com}). */
    private static final int EVENT_COM = -2147483645;

    /** An if3 component's first byte; anything else starts an old-style if1 one. */
    private static final int IF3_MARKER = 0xFF;

    /** "None" for a parent, font or animation, which are written as unsigned shorts. */
    private static final int NONE = CacheBytes.U16_MAX;

    /** A listener argument's kind byte. */
    private static final int INT_ARGUMENT = 0, STRING_ARGUMENT = 1;

    /** A component's full id: its interface in the high 16 bits, the component in the low. */
    private static final int COMPONENT_BITS = Short.SIZE;

    private static final int COMPONENT_MASK = (1 << COMPONENT_BITS) - 1;

    /** Component type bytes, the same in if1 and if3. */
    private static final class Type {
        static final int LAYER = 0;
        static final int RECTANGLE = 3;
        static final int TEXT = 4;
        static final int SPRITE = 5;
        static final int MODEL = 6;
        static final int LINE = 9;

        private Type() {}
    }

    /** The if3 component types and the dump's table name for each. */
    private enum Kind {
        LAYER(Type.LAYER, "Layer", true),
        RECTANGLE(Type.RECTANGLE, "Rectangle", true),
        TEXT(Type.TEXT, "Text", true),
        SPRITE(Type.SPRITE, "Sprite", true),
        MODEL(Type.MODEL, "Model", false),
        LINE(Type.LINE, "Line", false);

        final int type;
        final String table;

        /** Whether the server takes it. */
        final boolean writable;

        Kind(int type, String table, boolean writable) {
            this.type = type;
            this.table = table;
            this.writable = writable;
        }

        static Kind of(int type) {
            for (Kind k : values()) if (k.type == type) return k;
            return null;
        }
    }

    private static final List<String> LISTENERS =
            List.of(
                    "on_load",
                    "on_mouse_over",
                    "on_mouse_leave",
                    "on_target_leave",
                    "on_target_enter",
                    "on_var_transmit",
                    "on_inv_transmit",
                    "on_stat_transmit",
                    "on_timer",
                    "on_op",
                    "on_mouse_repeat",
                    "on_click",
                    "on_click_repeat",
                    "on_release",
                    "on_hold",
                    "on_drag",
                    "on_drag_complete",
                    "on_scroll_wheel");
    private static final List<String> TRIGGERS =
            List.of("var_transmit_triggers", "inv_transmit_triggers", "stat_transmit_triggers");
    private static final List<String> POSITION_MODES =
            List.of("Min", "Center", "Max", "MinThs", "CenterThs", "MaxThs");
    private static final List<String> SIZE_MODES = List.of("Abs", "Minus", "AbsThs");
    private static final List<String> TEXT_ALIGN = List.of("Min", "Center", "Max");
    private static final List<String> MENU_KINDS =
            List.of("Zero", "One", "Two", "Three", "Four", "Five", "Six", "Seven");

    private static final Map<Kind, Set<String>> KIND_FIELDS =
            Map.of(
                    Kind.LAYER, Set.of("scroll_width", "scroll_height", "no_click_through"),
                    Kind.RECTANGLE, Set.of("color", "fill", "opacity"),
                    Kind.TEXT,
                            Set.of(
                                    "font",
                                    "text",
                                    "line_height",
                                    "alignment_x",
                                    "alignment_y",
                                    "shadowed",
                                    "color"),
                    Kind.SPRITE,
                            Set.of(
                                    "sprite",
                                    "texture",
                                    "tilling",
                                    "opacity",
                                    "border_kind",
                                    "shadow_color",
                                    "flipped_vertically",
                                    "flipped_horizontally"));
    private static final Set<String> CS2_FIELDS;

    static {
        java.util.HashSet<String> s =
                new java.util.HashSet<>(
                        Set.of(
                                "hidden",
                                "align_x",
                                "align_y",
                                "align_width",
                                "align_height",
                                "actions",
                                "click_mask",
                                "op_base",
                                "drag_dead_zone",
                                "drag_dead_time",
                                "drag_render_behaviour",
                                "target_verb"));
        s.addAll(LISTENERS);
        s.addAll(TRIGGERS);
        CS2_FIELDS = Set.copyOf(s);
    }

    /**
     * A file the server would not take; the message names the component and why, as the server's
     * would.
     */
    public static final class Refused extends RuntimeException {
        Refused(String message) {
            super(message);
        }
    }

    private InterfaceToml() {}

    // --- encoding: the server's ------------------------------------------------------------

    /**
     * Each component of [toml] as the cache stores it, by component id; throws {@link Refused} like
     * the server.
     */
    public static Map<Integer, byte[]> encode(String toml, int interfaceId) {
        Map<String, Map<String, Object>> tables = parse(toml);
        List<Integer> ids = new ArrayList<>();
        for (String name : tables.keySet()) {
            if (name.matches("\\d+")) ids.add(Integer.parseInt(name));
        }
        ids.sort(null);
        if (ids.isEmpty()) throw new Refused("interface " + interfaceId + " has no components");
        for (int i = 0; i < ids.size(); i++) {
            if (ids.get(i) != i)
                throw new Refused(
                        "component ids must run 0 to "
                                + (ids.size() - 1)
                                + " without gaps (component "
                                + i
                                + " is missing)");
        }
        Map<Integer, byte[]> out = new TreeMap<>();
        for (int id : ids) {
            try {
                out.put(id, component(tables, id));
            } catch (Refused e) {
                throw new Refused(
                        "interface " + interfaceId + " component " + id + ": " + e.getMessage());
            }
        }
        return out;
    }

    private static byte[] component(Map<String, Map<String, Object>> tables, int id) {
        Map<String, Object> base = tables.get(String.valueOf(id));
        Map<String, Object> cs2 = tables.get(id + ".cs2");
        if (cs2 == null) {
            throw new Refused(
                    tables.containsKey(id + ".cs1")
                            ? "an old-style cs1 component, which the server does not take"
                            : "no [" + id + ".cs2] table");
        }
        Kind kind = null;
        for (Kind k : Kind.values()) {
            if (k.writable && tables.containsKey(id + ".cs2." + k.table)) {
                if (kind != null)
                    throw new Refused("needs exactly one of Layer, Rectangle, Text or Sprite");
                kind = k;
            }
        }
        if (kind == null) {
            List<String> others = new ArrayList<>();
            for (Kind k : Kind.values()) if (!k.writable) others.add(k.table);
            others.add("Other");
            for (String other : others) {
                if (tables.containsKey(id + ".cs2." + other))
                    throw new Refused("a " + other + " component, which the server does not take");
            }
            throw new Refused("needs one of Layer, Rectangle, Text or Sprite");
        }
        Map<String, Object> data = tables.get(id + ".cs2." + kind.table);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(IF3_MARKER);
        out.write(kind.type);
        s(out, num(base, "content", 0));
        s(out, num(base, "x", null));
        s(out, num(base, "y", null));
        s(out, num(base, "width", null));
        s(out, num(base, "height", null));
        out.write(mode(cs2, "align_width", SIZE_MODES));
        out.write(mode(cs2, "align_height", SIZE_MODES));
        out.write(mode(cs2, "align_x", POSITION_MODES));
        out.write(mode(cs2, "align_y", POSITION_MODES));
        int parent = num(base, "parent", -1);
        s(out, parent < 0 ? NONE : parent);
        out.write(bool(cs2, "hidden") ? 1 : 0);
        switch (kind) {
            case LAYER -> {
                s(out, num(data, "scroll_width", 0));
                s(out, num(data, "scroll_height", 0));
                out.write(bool(data, "no_click_through") ? 1 : 0);
            }
            case RECTANGLE -> {
                i(out, num(data, "color", 0));
                out.write(bool(data, "fill") ? 1 : 0);
                out.write(num(data, "opacity", 0));
            }
            case TEXT -> {
                int font = num(data, "font", -1);
                s(out, font < 0 ? NONE : font);
                str(out, string(data, "text", ""));
                out.write(num(data, "line_height", 0));
                out.write(mode(data, "alignment_x", TEXT_ALIGN));
                out.write(mode(data, "alignment_y", TEXT_ALIGN));
                out.write(bool(data, "shadowed") ? 1 : 0);
                i(out, num(data, "color", 0));
            }
            default -> {
                i(out, num(data, "sprite", -1));
                s(out, num(data, "texture", 0));
                out.write(bool(data, "tilling") ? 1 : 0);
                out.write(num(data, "opacity", 0));
                out.write(num(data, "border_kind", 0));
                i(out, num(data, "shadow_color", 0));
                out.write(bool(data, "flipped_vertically") ? 1 : 0);
                out.write(bool(data, "flipped_horizontally") ? 1 : 0);
            }
        }
        out.writeBytes(CacheBytes.u24Bytes(num(cs2, "click_mask", 0)));
        str(out, string(cs2, "op_base", ""));
        List<String> actions = strings(cs2, "actions");
        out.write(actions.size());
        for (String a : actions) str(out, a);
        out.write(num(cs2, "drag_dead_zone", 0));
        out.write(num(cs2, "drag_dead_time", 0));
        out.write(bool(cs2, "drag_render_behaviour") ? 1 : 0);
        str(out, string(cs2, "target_verb", ""));
        for (String name : LISTENERS) {
            Object hook = cs2.get(name);
            if (hook == null) {
                out.write(0);
                continue;
            }
            if (!(hook instanceof String text))
                throw new Refused(name + " must be text, \"script(arguments)\"");
            List<Object> args = listener(text);
            out.write(args.size());
            for (Object arg : args) {
                if (arg instanceof Integer n) {
                    out.write(INT_ARGUMENT);
                    i(out, n);
                } else {
                    out.write(STRING_ARGUMENT);
                    str(out, (String) arg);
                }
            }
        }
        for (String name : TRIGGERS) {
            Object v = cs2.get(name);
            List<?> values = v == null ? List.of() : v instanceof List<?> l ? l : null;
            if (values == null) throw new Refused(name + " must be a list of numbers");
            out.write(values.size());
            for (Object n : values) {
                if (!(n instanceof Integer x))
                    throw new Refused(name + " must be a list of numbers");
                i(out, x);
            }
        }
        for (String key : data.keySet()) {
            if (!KIND_FIELDS.get(kind).contains(key))
                throw new Refused(
                        "unknown field " + key + " in [" + id + ".cs2." + kind.table + "]");
        }
        for (String key : cs2.keySet()) {
            if (!CS2_FIELDS.contains(key))
                throw new Refused("unknown field " + key + " in [" + id + ".cs2]");
        }
        return out.toByteArray();
    }

    private static final Pattern HOOK = Pattern.compile("^\\s*(\\d+)\\s*\\((.*)\\)\\s*$");

    /**
     * "44(id, 832)": the script, then its arguments: id, interface:component, a number, or "text".
     */
    private static List<Object> listener(String text) {
        Matcher m = HOOK.matcher(text);
        if (!m.find()) throw new Refused("can't read the hook \"" + text + "\"");
        List<Object> args = new ArrayList<>();
        args.add(Integer.parseInt(m.group(1)));
        String inner = m.group(2).trim();
        if (!inner.isEmpty()) {
            for (String raw : inner.split(",")) {
                String arg = raw.trim();
                if (arg.equals("id")) args.add(EVENT_COM);
                else if (arg.matches("-?\\d+")) args.add(Integer.parseInt(arg));
                else if (arg.matches("\\d+:\\d+")) {
                    String[] p = arg.split(":");
                    args.add(component(Integer.parseInt(p[0]), Integer.parseInt(p[1])));
                } else if (arg.length() >= 2 && arg.startsWith("\"") && arg.endsWith("\""))
                    args.add(arg.substring(1, arg.length() - 1));
                else
                    throw new Refused(
                            "can't read the argument \"" + arg + "\" of \"" + text + "\"");
            }
        }
        return args;
    }

    private static int num(Map<String, Object> table, String key, Integer fallback) {
        Object v = table.containsKey(key) ? table.get(key) : fallback;
        if (v == null) throw new Refused("missing " + key);
        if (!(v instanceof Integer n)) throw new Refused(key + " must be a number");
        return n;
    }

    private static boolean bool(Map<String, Object> table, String key) {
        Object v = table.getOrDefault(key, false);
        if (!(v instanceof Boolean b)) throw new Refused(key + " must be true or false");
        return b;
    }

    private static String string(Map<String, Object> table, String key, String fallback) {
        Object v = table.getOrDefault(key, fallback);
        if (!(v instanceof String s)) throw new Refused(key + " must be text");
        return s;
    }

    private static List<String> strings(Map<String, Object> table, String key) {
        Object v = table.get(key);
        if (v == null) return List.of();
        List<String> out = new ArrayList<>();
        if (v instanceof List<?> l)
            for (Object o : l) {
                if (!(o instanceof String s)) throw new Refused(key + " must be a list of text");
                out.add(s);
            }
        else throw new Refused(key + " must be a list of text");
        return out;
    }

    private static int mode(Map<String, Object> table, String key, List<String> modes) {
        String name = string(table, key, modes.get(0));
        int i = modes.indexOf(name);
        if (i < 0)
            throw new Refused(
                    key
                            + " = \""
                            + name
                            + "\" is not supported ("
                            + String.join(", ", modes)
                            + ")");
        return i;
    }

    private static void s(ByteArrayOutputStream out, int v) {
        out.writeBytes(CacheBytes.u16Bytes(v));
    }

    private static void i(ByteArrayOutputStream out, int v) {
        out.writeBytes(CacheBytes.i32Bytes(v));
    }

    private static void str(ByteArrayOutputStream out, String v) {
        out.writeBytes(CacheBytes.string(v));
    }

    private static int component(int interfaceId, int id) {
        return interfaceId << COMPONENT_BITS | id;
    }

    // --- the server's small TOML reader ------------------------------------------------------

    /**
     * [tables], key = number / "text" / true / false / [one-line lists], # comments: no more, as
     * the server reads.
     */
    static Map<String, Map<String, Object>> parse(String text) {
        Map<String, Map<String, Object>> tables = new LinkedHashMap<>();
        Map<String, Object> current = new LinkedHashMap<>();
        tables.put("", current);
        String[] lines = text.split("\r?\n", -1);
        for (int n = 0; n < lines.length; n++) {
            String line = lines[n].trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            if (line.startsWith("[")) {
                if (!line.endsWith("]"))
                    throw new Refused("line " + (n + 1) + ": unclosed table name");
                String name = line.substring(1, line.length() - 1).trim();
                if (tables.containsKey(name))
                    throw new Refused("line " + (n + 1) + ": table [" + name + "] given twice");
                current = new LinkedHashMap<>();
                tables.put(name, current);
                continue;
            }
            int eq = line.indexOf('=');
            if (eq <= 0) throw new Refused("line " + (n + 1) + ": expected key = value");
            current.put(line.substring(0, eq).trim(), value(line.substring(eq + 1).trim(), n + 1));
        }
        return tables;
    }

    private static Object value(String text, int line) {
        if (text.equals("true")) return true;
        if (text.equals("false")) return false;
        if (text.startsWith("\"")) {
            if (text.length() < 2 || !text.endsWith("\""))
                throw new Refused("line " + line + ": unclosed text");
            return text.substring(1, text.length() - 1).replace("\\\"", "\"").replace("\\\\", "\\");
        }
        if (text.startsWith("[")) {
            if (!text.endsWith("]"))
                throw new Refused("line " + line + ": lists must be on one line");
            String inner = text.substring(1, text.length() - 1).trim();
            List<Object> out = new ArrayList<>();
            if (!inner.isEmpty())
                for (String item : splitList(inner)) out.add(value(item.trim(), line));
            return out;
        }
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException e) {
            throw new Refused("line " + line + ": can't read the value " + text);
        }
    }

    private static List<String> splitList(String inner) {
        List<String> items = new ArrayList<>();
        StringBuilder item = new StringBuilder();
        boolean quoted = false;
        for (char c : inner.toCharArray()) {
            if (c == '"') quoted = !quoted;
            if (c == ',' && !quoted) {
                items.add(item.toString());
                item.setLength(0);
            } else {
                item.append(c);
            }
        }
        if (!item.toString().isBlank()) items.add(item.toString());
        return items;
    }

    // --- decoding: a cache's interface as TOML ------------------------------------------------

    /** Interface [interfaceId]'s components ([files], by component id) as TOML. */
    public static String decode(int interfaceId, Map<Integer, byte[]> files) {
        StringBuilder out = new StringBuilder();
        int count = files.size();
        for (Map.Entry<Integer, byte[]> e : new TreeMap<>(files).entrySet()) {
            byte[] b = e.getValue();
            if (out.length() > 0) out.append('\n');
            if (b.length > 0 && Byte.toUnsignedInt(b[0]) == IF3_MARKER)
                if3(out, interfaceId, count, e.getKey(), b);
            else if1(out, interfaceId, e.getKey(), b);
        }
        return out.toString();
    }

    private static void if3(StringBuilder out, int interfaceId, int count, int id, byte[] bytes) {
        ByteBuffer b = ByteBuffer.wrap(bytes);
        b.get();
        int type = CacheBytes.u8(b);
        Kind k = Kind.of(type);
        if (k == null)
            throw new IllegalArgumentException(
                    "component " + id + " has type " + type + ", which this does not know");
        int content = u16(b);
        int x = b.getShort(), y = b.getShort(), width = u16(b);
        int height = k == Kind.LINE ? b.getShort() : u16(b);
        int widthMode = b.get(), heightMode = b.get(), xMode = b.get(), yMode = b.get();
        int parent = u16(b);
        boolean hidden = b.get() == 1;
        out.append('[').append(id).append("]\n");
        kv(out, "x", x);
        kv(out, "y", y);
        kv(out, "width", width);
        kv(out, "height", height);
        kv(out, "content", content);
        kv(out, "parent", parent == NONE ? -1 : parent);
        StringBuilder kind = new StringBuilder();
        String kindName = k.table;
        switch (k) {
            case LAYER -> {
                kv(kind, "scroll_width", u16(b));
                kv(kind, "scroll_height", u16(b));
                kv(kind, "no_click_through", b.get() == 1);
            }
            case RECTANGLE -> {
                kv(kind, "color", b.getInt());
                kv(kind, "fill", b.get() == 1);
                kv(kind, "opacity", CacheBytes.u8(b));
            }
            case TEXT -> {
                int font = u16(b);
                kv(kind, "font", font == NONE ? -1 : font);
                kv(kind, "text", quote(string(b)));
                kv(kind, "line_height", CacheBytes.u8(b));
                kv(kind, "alignment_x", quote(name(TEXT_ALIGN, CacheBytes.u8(b))));
                kv(kind, "alignment_y", quote(name(TEXT_ALIGN, CacheBytes.u8(b))));
                kv(kind, "shadowed", b.get() == 1);
                kv(kind, "color", b.getInt());
            }
            case SPRITE -> {
                kv(kind, "sprite", b.getInt());
                kv(kind, "texture", u16(b));
                kv(kind, "tilling", b.get() == 1);
                kv(kind, "opacity", CacheBytes.u8(b));
                kv(kind, "border_kind", CacheBytes.u8(b));
                kv(kind, "shadow_color", b.getInt());
                kv(kind, "flipped_vertically", b.get() == 1);
                kv(kind, "flipped_horizontally", b.get() == 1);
            }
            case MODEL -> {
                // Revision 241's model: an int id, then the dump's fields, an unused short ("idk")
                // and two more
                // shorts when the width or height is not absolute. RuneLite's InterfaceLoader reads
                // the second only
                // for a non-absolute height, which leaves 2 bytes over on the 4 models (of 4,799,
                // measured
                // 2026-11-28) with a relative width and an absolute height; every model decodes
                // exactly when either
                // mode brings both.
                kv(kind, "id", b.getInt());
                kv(kind, "offset_x2d", (int) b.getShort());
                kv(kind, "offset_y2d", (int) b.getShort());
                kv(kind, "rotation_x", u16(b));
                kv(kind, "rotation_z", u16(b));
                kv(kind, "rotation_y", u16(b));
                kv(kind, "zoom", u16(b));
                int anim = u16(b);
                kv(kind, "animation", anim == NONE ? -1 : anim);
                kv(kind, "orthogonal", b.get() == 1);
                kv(kind, "idk", u16(b));
                if (widthMode != 0) kv(kind, "height_override", u16(b));
                if (widthMode != 0 || heightMode != 0) kv(kind, "idk2", u16(b));
            }
            case LINE -> {
                kv(kind, "width", CacheBytes.u8(b));
                kv(kind, "color", b.getInt());
                kv(kind, "direction", CacheBytes.u8(b));
            }
        }
        StringBuilder cs2 = new StringBuilder();
        if (hidden) kv(cs2, "hidden", true);
        kv(cs2, "align_x", quote(name(POSITION_MODES, xMode)));
        kv(cs2, "align_y", quote(name(POSITION_MODES, yMode)));
        kv(cs2, "align_width", quote(name(SIZE_MODES, widthMode)));
        kv(cs2, "align_height", quote(name(SIZE_MODES, heightMode)));
        int mask = CacheBytes.u24(b);
        String opBase = string(b);
        int actions = CacheBytes.u8(b);
        List<String> list = new ArrayList<>();
        for (int i = 0; i < actions; i++) list.add(quote(string(b)));
        kv(cs2, "actions", "[" + String.join(", ", list) + "]");
        if (mask != 0) kv(cs2, "click_mask", mask);
        if (!opBase.isEmpty()) kv(cs2, "op_base", quote(opBase));
        int zone = CacheBytes.u8(b), time = CacheBytes.u8(b);
        boolean render = b.get() == 1;
        String verb = string(b);
        if (zone != 0) kv(cs2, "drag_dead_zone", zone);
        if (time != 0) kv(cs2, "drag_dead_time", time);
        if (render) kv(cs2, "drag_render_behaviour", true);
        if (!verb.isEmpty()) kv(cs2, "target_verb", quote(verb));
        for (String name : LISTENERS) {
            int n = CacheBytes.u8(b);
            if (n == 0) continue;
            List<String> args = new ArrayList<>();
            int script = 0;
            for (int i = 0; i < n; i++) {
                boolean text = b.get() == STRING_ARGUMENT;
                if (i == 0 && !text) {
                    script = b.getInt();
                    continue;
                }
                if (text) args.add(quote(string(b)));
                else args.add(arg(b.getInt(), interfaceId, count));
            }
            kv(cs2, name, quote(script + "(" + String.join(", ", args) + ")"));
        }
        for (String name : TRIGGERS) {
            int n = CacheBytes.u8(b);
            if (n == 0) continue;
            List<String> values = new ArrayList<>();
            for (int i = 0; i < n; i++) values.add(String.valueOf(b.getInt()));
            kv(cs2, name, "[" + String.join(", ", values) + "]");
        }
        if (b.hasRemaining())
            throw new IllegalArgumentException(
                    "component " + id + " has " + b.remaining() + " bytes this does not read");
        out.append("\n[").append(id).append(".cs2]\n").append(cs2);
        out.append("\n[").append(id).append(".cs2.").append(kindName).append("]\n").append(kind);
    }

    /** An if1 component, in the dump's cs1 fields, from RuneLite's loader. */
    private static void if1(StringBuilder out, int interfaceId, int id, byte[] bytes) {
        InterfaceDefinition d = new InterfaceLoader().load(component(interfaceId, id), bytes);
        out.append('[').append(id).append("]\n");
        kv(out, "x", d.originalX);
        kv(out, "y", d.originalY);
        kv(out, "width", d.originalWidth);
        kv(out, "height", d.originalHeight);
        kv(out, "content", d.contentType);
        kv(out, "parent", d.parentId == -1 ? -1 : d.parentId & COMPONENT_MASK);
        out.append("\n[").append(id).append(".cs1]\n");
        kv(out, "opacity", d.opacity);
        kv(out, "hovered_sibling_id", d.hoveredSiblingId);
        kv(out, "menu_kind", quote(name(MENU_KINDS, d.menuType)));
        if (d.tooltip != null && !d.tooltip.isEmpty()) kv(out, "tooltip", quote(d.tooltip));
        out.append("\n[").append(id).append(".cs1.");
        switch (d.type) {
            case Type.LAYER -> {
                out.append("Layer]\n");
                kv(out, "scroll_height", d.scrollHeight);
                kv(out, "hidden", false);
            }
            case Type.RECTANGLE -> {
                out.append("DynamicRectangle]\n");
                kv(out, "filled", d.filled);
                kv(
                        out,
                        "default",
                        "{ color = "
                                + d.textColor
                                + ", color_hover = "
                                + d.hoveredTextColor
                                + " }");
                kv(
                        out,
                        "alternate",
                        "{ color = "
                                + d.alternateTextColor
                                + ", color_hover = "
                                + d.alternateHoveredTextColor
                                + " }");
            }
            case Type.TEXT -> {
                out.append("DynamicText]\n");
                kv(out, "align_x", quote(name(TEXT_ALIGN, d.xTextAlignment)));
                kv(out, "align_y", quote(name(TEXT_ALIGN, d.yTextAlignment)));
                kv(out, "line_height", d.lineHeight);
                kv(out, "font", d.fontId);
                kv(out, "shadowed", d.textShadowed);
                kv(
                        out,
                        "default",
                        "{ text = "
                                + quote(d.text == null ? "" : d.text)
                                + ", color_hovered = "
                                + d.hoveredTextColor
                                + ", color = "
                                + d.textColor
                                + " }");
                kv(
                        out,
                        "alternate",
                        "{ text = "
                                + quote(d.alternateText == null ? "" : d.alternateText)
                                + ", color_hovered = "
                                + d.alternateHoveredTextColor
                                + ", color = "
                                + d.alternateTextColor
                                + " }");
            }
            case Type.SPRITE -> {
                out.append("DynamicSprite]\n");
                kv(out, "default", "{ id = " + d.spriteId + " }");
                kv(out, "alternate", "{ id = " + d.alternateSpriteId + " }");
            }
            case Type.MODEL -> {
                out.append("DynamicModel]\n");
                kv(out, "zoom", d.modelZoom);
                kv(out, "rotation_x", d.rotationX);
                kv(out, "rotation_z", d.rotationZ);
                kv(out, "default", "{ id = " + d.modelId + ", animation = " + d.animation + " }");
                kv(
                        out,
                        "alternate",
                        "{ id = "
                                + d.alternateModelId
                                + ", animation = "
                                + d.alternateAnimation
                                + " }");
            }
            default -> {
                out.append("SimpleText]\n");
                kv(out, "text", quote(d.text == null ? "" : d.text));
            }
        }
    }

    /**
     * A listener's number: the component itself as "id", one of this interface's as
     * "interface:component".
     */
    private static String arg(int v, int interfaceId, int count) {
        if (v == EVENT_COM) return "id";
        if (v >>> COMPONENT_BITS == interfaceId && (v & COMPONENT_MASK) < count && interfaceId > 0)
            return interfaceId + ":" + (v & COMPONENT_MASK);
        return String.valueOf(v);
    }

    private static String name(List<String> names, int i) {
        return i >= 0 && i < names.size() ? names.get(i) : String.valueOf(i);
    }

    private static int u16(ByteBuffer b) {
        return CacheBytes.u16(b);
    }

    private static String string(ByteBuffer b) {
        return CacheBytes.readString(b);
    }

    private static String quote(String s) {
        return '"' + s.replace("\\", "\\\\").replace("\"", "\\\"") + '"';
    }

    private static void kv(StringBuilder out, String key, Object value) {
        out.append(key).append(" = ").append(value).append('\n');
    }
}
