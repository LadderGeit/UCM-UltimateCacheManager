package com.ucm.render;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The fonts a widget's text can be set to, named rather than numbered.
 *
 * <p>Only four are offered. The cache holds around twenty folders that look like fonts - a full
 * 256-glyph character set each - but the rest do not render in game, so listing them would only
 * offer choices that quietly produce nothing. These are the ones the browser editor uses, plus the
 * quill.
 *
 * <p>A widget already set to some other id keeps it: {@link #labelFor} shows an unrecognised font
 * as its own number rather than as a valid one, and the picker adds it to the list so selecting
 * something else is a deliberate act. Around 180 components in a stock dump use fonts outside this
 * list, and snapping them to 494 on sight would change what they render as.
 */
public final class FontCatalogue {

    private static final Map<Integer, String> NAMES = new LinkedHashMap<>();

    static {
        NAMES.put(494, "small");
        NAMES.put(495, "regular");
        NAMES.put(496, "bold");
        NAMES.put(497, "quill");
    }

    /** A font that can be chosen. */
    public static final class Font {
        public final int id;
        public final String name;

        Font(int id, String name) {
            this.id = id;
            this.name = name;
        }

        /** What the dropdown shows: "495 - regular". */
        public String label() {
            return id + " - " + name;
        }
    }

    private static final List<Font> FONTS;

    static {
        List<Font> all = new ArrayList<>();
        for (Map.Entry<Integer, String> e : NAMES.entrySet()) {
            all.add(new Font(e.getKey(), e.getValue()));
        }
        FONTS = List.copyOf(all);
    }

    private FontCatalogue() {}

    /** The fonts on offer, in id order. */
    public static List<Font> fonts() {
        return FONTS;
    }

    /**
     * The label for one id.
     *
     * <p>An id outside the four is shown as itself rather than being replaced with something valid
     * - a widget referencing another font is worth seeing, not quietly rewriting.
     */
    public static String labelFor(Integer id) {
        if (id == null) return "";
        String name = NAMES.get(id);
        return name == null ? String.valueOf(id) : id + " - " + name;
    }

    /** The id a label came from, for reading a selection back. */
    public static Integer idOfLabel(String label) {
        if (label == null) return null;
        int dash = label.indexOf(" - ");
        String head = dash < 0 ? label.trim() : label.substring(0, dash).trim();
        try {
            return Integer.valueOf(head);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
