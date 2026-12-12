package com.ucm.toml;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Human names for components, stored in the widget file itself.
 *
 * <p>The browser editor keeps renames in browser storage, so they are invisible to anyone else and
 * lost when the profile is cleared. Here a name is written into the file as a TOML comment directly
 * under the component's header:
 *
 * <pre>
 * [57]
 * # name = "Search box"
 * x = 12
 * </pre>
 *
 * <p>Comments are valid TOML and carry no meaning to the cache packer, so the packed cache is
 * byte-identical whether or not names are present. They also survive {@link
 * Components#renumberCanonical} and {@link Reorder#swapIds}, which rewrite {@code [N]} headers but
 * never comment lines.
 */
public final class Naming {

    private Naming() {}

    private static final Pattern NAME_LINE =
            Pattern.compile("(?m)^#\\s*name\\s*=\\s*\"(.*)\"\\s*$");

    /**
     * The same line plus its terminator. Removing the text alone would leave a blank line behind,
     * so clearing a name would not restore the file to what it was before it was set.
     */
    private static final Pattern NAME_LINE_WITH_BREAK =
            Pattern.compile("(?m)^#\\s*name\\s*=\\s*\".*\"\\s*(\\R|$)");

    /** The stored name for this block, or null when it has none. */
    public static String nameOf(String blockText) {
        if (blockText == null) return null;
        Matcher m = NAME_LINE.matcher(blockText);
        return m.find() ? unescape(m.group(1)) : null;
    }

    /**
     * Sets or clears a component's name.
     *
     * @param name the new name; null or blank removes the comment entirely rather than leaving an
     *     empty one behind
     * @return the block text with the name applied
     */
    public static String setName(String blockText, int id, String name) {
        String cleaned = name == null ? null : name.trim();
        String stripped = NAME_LINE_WITH_BREAK.matcher(blockText).replaceAll("");
        if (cleaned == null || cleaned.isEmpty()) return stripped;

        String comment = "# name = \"" + escape(cleaned) + "\"";
        String header = "[" + id + "]";
        String[] lines = stripped.split("\n", -1);
        StringBuilder out = new StringBuilder();
        boolean placed = false;
        for (int i = 0; i < lines.length; i++) {
            out.append(lines[i]);
            if (i < lines.length - 1) out.append('\n');
            if (!placed && lines[i].trim().equals(header)) {
                out.append(comment).append('\n');
                placed = true;
            }
        }
        // A block with no recognisable header is not something to guess at;
        // returning it untouched loses the rename but never corrupts the file.
        return placed ? out.toString() : blockText;
    }

    /** Quotes that would end the TOML string early, and literal backslashes. */
    private static String escape(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static String unescape(String s) {
        return s.replace("\\\"", "\"").replace("\\\\", "\\");
    }
}
