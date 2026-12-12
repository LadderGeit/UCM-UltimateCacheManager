package com.ucm.toml;

import static com.ucm.toml.TomlFile.*;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A component's typed view, ported from {@code compInfo()} in js/toml.js.
 *
 * <p>Both dialects are handled: cs2 (modern - Layer/Sprite/Text/Rectangle) and cs1 (legacy -
 * Layer1/Sprite1/DynText/Rect1). The kind is decided by which sub-section exists, in the same
 * priority order the JS uses.
 */
public final class CompInfo {

    /** A text component's label shows this much of its text. */
    private static final int LABEL_CHARS = 24;

    /** Section suffix -> kind name, in resolution order. */
    private static final Map<String, String> KIND_SECTIONS = new LinkedHashMap<>();

    static {
        KIND_SECTIONS.put(".cs2.Text", "Text");
        KIND_SECTIONS.put(".cs2.Sprite", "Sprite");
        KIND_SECTIONS.put(".cs2.Rectangle", "Rectangle");
        KIND_SECTIONS.put(".cs2.Layer", "Layer");
        KIND_SECTIONS.put(".cs2.Model", "Model");
        KIND_SECTIONS.put(".cs1.Layer", "Layer1");
        KIND_SECTIONS.put(".cs1.DynamicText", "DynText");
        KIND_SECTIONS.put(".cs1.DynamicSprite", "Sprite1");
        KIND_SECTIONS.put(".cs1.DynamicRectangle", "Rect1");
        KIND_SECTIONS.put(".cs1.DynamicModel", "Model1");
        KIND_SECTIONS.put(".cs1.Sprites", "Inv1");
        KIND_SECTIONS.put(".cs1.SimpleText", "Text1");
    }

    public int id;

    /** Human name from the file's {@code # name = "…"} comment, or null. */
    public String name;

    public Integer x, y, w, h, parent;
    public String kind = "Layer";
    public String kindSuffix;
    public boolean cs1;
    public boolean hasActions;
    public boolean hidden;

    /**
     * The client's event mask: which clicks and drags this component accepts. Null when the key is
     * absent, which the client reads as "no events" - a component nothing can click.
     */
    public Integer clickMask;

    /**
     * The op names the client offers on right-click, comma separated.
     *
     * <p>A click mask without one of these is inert: the mask says which ops are enabled, the name
     * is what the client puts in the menu, and with no menu entry there is nothing to click.
     */
    public String actions = "";

    public String alignX = "Min", alignY = "Min", alignW = "Abs", alignH = "Abs";

    // text
    public String text;
    public Integer font;
    public Integer color;
    public String ax, ay;
    public Boolean shadowed;

    /** Pixels between wrapped lines; 0 means the font's own spacing. */
    public Integer lineHeight;

    // sprite
    public Integer sprite;
    public boolean tiling, flipV, flipH;
    public int angle;

    /** The sprite's drop shadow, as a signed colour like {@link #color}. */
    public Integer shadowColor;

    /** Which of the client's canned borders is drawn round the sprite. */
    public Integer borderKind;

    // layer
    public int scrollH;

    // rectangle
    public Boolean fill;
    public Integer opacity;

    public static CompInfo of(TomlFile.Block b) {
        String t = b.text;
        int id = b.id;
        CompInfo i = new CompInfo();
        i.id = id;
        i.x = getInt(t, id, "", "x");
        i.y = getInt(t, id, "", "y");
        i.w = getInt(t, id, "", "width");
        i.h = getInt(t, id, "", "height");
        i.parent = getInt(t, id, "", "parent");
        i.name = Naming.nameOf(t);
        i.cs1 = t.contains("[" + id + ".cs1]");

        for (Map.Entry<String, String> e : KIND_SECTIONS.entrySet()) {
            if (hasSection(t, id, e.getKey())) {
                i.kind = e.getValue();
                i.kindSuffix = e.getKey();
                break;
            }
        }

        String acts = getRaw(t, id, ".cs2", "actions");
        i.hasActions = acts != null && !acts.trim().equals("[]") && acts.contains("\"");
        i.actions = namesOf(acts);

        i.clickMask = getInt(t, id, ".cs2", "click_mask");
        if (i.clickMask == null) i.clickMask = getInt(t, id, ".cs1", "click_mask");

        i.hidden =
                Boolean.TRUE.equals(getBool(t, id, ".cs2", "hidden"))
                        || Boolean.TRUE.equals(getBool(t, id, ".cs1.Layer", "hidden"));

        i.alignX = or(getStr(t, id, ".cs2", "align_x"), "Min");
        i.alignY = or(getStr(t, id, ".cs2", "align_y"), "Min");
        i.alignW = or(getStr(t, id, ".cs2", "align_width"), "Abs");
        i.alignH = or(getStr(t, id, ".cs2", "align_height"), "Abs");

        switch (i.kind) {
            case "Text":
                {
                    i.text = getStr(t, id, ".cs2.Text", "text");
                    i.font = getInt(t, id, ".cs2.Text", "font");
                    i.color = getInt(t, id, ".cs2.Text", "color");
                    i.ax = getStr(t, id, ".cs2.Text", "alignment_x");
                    i.ay = getStr(t, id, ".cs2.Text", "alignment_y");
                    i.shadowed = getBool(t, id, ".cs2.Text", "shadowed");
                    i.lineHeight = getInt(t, id, ".cs2.Text", "line_height");
                    break;
                }
            case "DynText":
                {
                    String dv = getRaw(t, id, ".cs1.DynamicText", "default");
                    i.text = group(dv, "text = \"(.*?)\"", 1, "");
                    // The negative lookbehind keeps hovered_color from matching.
                    String c = group(dv, "(?<!hovered_)color = (-?\\d+)\\s*\\}", 1, null);
                    i.color = c != null ? Integer.parseInt(c) : -1;
                    i.font = getInt(t, id, ".cs1.DynamicText", "font");
                    i.ax = getStr(t, id, ".cs1.DynamicText", "align_x");
                    // The engine top-aligns IF1 text, so Min is the right default.
                    i.ay = or(getStr(t, id, ".cs1.DynamicText", "align_y"), "Min");
                    i.shadowed = getBool(t, id, ".cs1.DynamicText", "shadowed");
                    break;
                }
            case "Sprite":
                {
                    i.sprite = getInt(t, id, i.kindSuffix, "sprite");
                    i.tiling = Boolean.TRUE.equals(getBool(t, id, i.kindSuffix, "tilling"));
                    i.flipV =
                            Boolean.TRUE.equals(getBool(t, id, i.kindSuffix, "flipped_vertically"));
                    i.flipH =
                            Boolean.TRUE.equals(
                                    getBool(t, id, i.kindSuffix, "flipped_horizontally"));
                    // "texture" is the packer's name for the client's spriteAngle: a
                    // u16 where a full turn is 65536, so 16384 == 90 degrees.
                    Integer a = getInt(t, id, i.kindSuffix, "texture");
                    i.angle = a == null ? 0 : a;
                    i.opacity = getInt(t, id, i.kindSuffix, "opacity");
                    i.shadowColor = getInt(t, id, i.kindSuffix, "shadow_color");
                    i.borderKind = getInt(t, id, i.kindSuffix, "border_kind");
                    break;
                }
            case "Sprite1":
                {
                    String dv = getRaw(t, id, ".cs1.DynamicSprite", "default");
                    String m = group(dv, "id = (-?\\d+)", 1, null);
                    i.sprite = m != null ? Integer.parseInt(m) : -1;
                    break;
                }
            case "Layer":
            case "Layer1":
                {
                    Integer s = getInt(t, id, ".cs2.Layer", "scroll_height");
                    if (s == null) s = getInt(t, id, ".cs1.Layer", "scroll_height");
                    i.scrollH = s == null ? 0 : s;
                    break;
                }
            case "Rectangle":
                {
                    i.color = getInt(t, id, i.kindSuffix, "color");
                    i.fill = getBool(t, id, i.kindSuffix, "fill");
                    i.opacity = getInt(t, id, i.kindSuffix, "opacity");
                    break;
                }
            case "Rect1":
                {
                    i.fill = getBool(t, id, i.kindSuffix, "filled");
                    String dv = getRaw(t, id, i.kindSuffix, "default");
                    // Two fixed-length lookbehinds: Java rejects the JS (?<!hover_?).
                    String m = group(dv, "(?<!hover_)(?<!hover)color = (-?\\d+)", 1, null);
                    Integer parsed = m == null ? null : TomlFile.toInt(m);
                    i.color = parsed == null ? 0 : parsed;
                    i.opacity = 0;
                    break;
                }
            default:
                break;
        }
        return i;
    }

    /** Short label for trees and lists: "#12 Sprite" or "#12 Text \"Bank\"". */
    /** {@code ["Store-1", "Examine"]} becomes {@code Store-1, Examine}. */
    static String namesOf(String rawList) {
        if (rawList == null) return "";
        StringBuilder out = new StringBuilder();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"(.*?)\"").matcher(rawList);
        while (m.find()) {
            if (out.length() > 0) out.append(", ");
            out.append(m.group(1));
        }
        return out.toString();
    }

    /** The inverse: {@code Store-1, Examine} becomes a TOML list. */
    public static String rawList(String names) {
        if (names == null || names.trim().isEmpty()) return "[]";
        StringBuilder out = new StringBuilder("[");
        for (String part : names.split(",")) {
            String name = part.trim();
            if (name.isEmpty()) continue;
            if (out.length() > 1) out.append(", ");
            out.append('"').append(name.replace("\"", "")).append('"');
        }
        return out.append(']').toString();
    }

    /**
     * What identifies this component beyond its id and its kind: the name the builder gave it, else
     * the text it shows or the sprite it draws.
     *
     * <p>A name is what the person building the widget called it, so it wins over the cache's
     * placeholder text.
     *
     * @return an empty string when there is nothing to go on - a bare layer
     */
    public String detail() {
        if (name != null && !name.isEmpty()) return name;
        if (text != null && !text.isEmpty()) {
            return "\""
                    + (text.length() > LABEL_CHARS ? text.substring(0, LABEL_CHARS) + "…" : text)
                    + "\"";
        }
        if (sprite != null && sprite >= 0) return String.valueOf(sprite);
        return "";
    }

    /**
     * The Layers row: the id, then whatever identifies it.
     *
     * <p>No kind. Every row already carries the glyph for its kind and is coloured by it, so
     * spelling it out again cost a third of the row's width to say what the icon at the front of it
     * had already said.
     */
    public String rowLabel() {
        String detail = detail();
        return detail.isEmpty() ? "#" + id : "#" + id + "  " + detail;
    }

    /** Id, kind and detail - for anywhere the kind is not already on screen. */
    public String label() {
        String detail = detail();
        if (detail.isEmpty()) return "#" + id + " " + kind;
        String gap = (name != null && !name.isEmpty()) ? "  " : " ";
        return "#" + id + " " + kind + gap + detail;
    }

    private static String or(String v, String fallback) {
        return v == null ? fallback : v;
    }

    private static String group(String src, String regex, int g, String fallback) {
        if (src == null) return fallback;
        Matcher m = Pattern.compile(regex).matcher(src);
        return m.find() ? m.group(g) : fallback;
    }
}
