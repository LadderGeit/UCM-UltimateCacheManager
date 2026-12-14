package com.ucm.toml;

/**
 * The starting text for a brand-new widget file.
 *
 * <p>Pure string builders, deliberately free of Swing and of file IO, so the headless tests can
 * check what lands on disk. The panel owns the dialogs and the writing; this owns the content.
 *
 * <p>Ported from the browser editor's "New widget" templates so both tools produce byte-identical
 * files for the same choice.
 */
public final class WidgetTemplates {

    /**
     * In 855, the standard window: its frame is components 0 to this, and this one is the title.
     */
    private static final int FRAME_LAST = 13, FRAME_TITLE = 12;

    private WidgetTemplates() {}

    /** The templates offered when creating a widget. */
    public enum Kind {
        WINDOW("Standard window (clone the 855 frame)"),
        BLANK("Blank root layer"),
        TAB("Tab panel (no root layer, #0 pinned at parent -1)"),
        DUPLICATE("Duplicate an existing widget");

        public final String label;

        Kind(String label) {
            this.label = label;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    /** A root layer the size of the game screen (Layout.SCREEN_W x SCREEN_H) and nothing else. */
    public static String blankRoot(int id) {
        return "root = "
                + id
                + "\n"
                + "\n[0]\nx = 0\ny = 0\nwidth = "
                + Layout.SCREEN_W
                + "\nheight = "
                + Layout.SCREEN_H
                + "\n"
                + "content = 0\nparent = -1\n"
                + "\n[0.cs2]\nalign_x = \"Min\"\nalign_y = \"Min\"\n"
                + "align_width = \"Abs\"\nalign_height = \"Abs\"\nactions = []\n"
                + "\n[0.cs2.Layer]\nscroll_width = 0\nscroll_height = 0\n"
                + "no_click_through = false\n";
    }

    /**
     * A tab panel has no root layer: its pieces sit at {@code parent = -1} and the game sizes the
     * interface from whatever container it is opened into. #0 comes first so it is drawn behind,
     * which is how a header sprite stays pinned while the rest scrolls.
     */
    public static String tabPanel(int id, int spriteId) {
        return "root = "
                + id
                + "\n"
                + "\n[0]\nx = 0\ny = 3\nwidth = 190\nheight = 25\n"
                + "content = 0\nparent = -1\n"
                + "\n[0.cs2]\nalign_x = \"Min\"\nalign_y = \"Min\"\n"
                + "align_width = \"Abs\"\nalign_height = \"Abs\"\nactions = []\n"
                + "\n[0.cs2.Sprite]\nsprite = "
                + spriteId
                + "\ntexture = 0\n"
                + "tilling = false\nopacity = 0\nborder_kind = 0\nshadow_color = 0\n"
                + "flipped_vertically = false\nflipped_horizontally = false\n"
                + "\n[1]\nx = 39\ny = 8\nwidth = 120\nheight = 16\n"
                + "content = 0\nparent = -1\n"
                + "\n[1.cs2]\nalign_x = \"Min\"\nalign_y = \"Min\"\n"
                + "align_width = \"Abs\"\nalign_height = \"Abs\"\nactions = []\n"
                + "\n[1.cs2.Text]\nalignment_x = \"Min\"\nalignment_y = \"Center\"\n"
                + "font = 495\nline_height = 0\ntext = \"New Tab\"\nshadowed = true\n"
                + "color = -3305141\n";
    }

    /**
     * The standard window chrome lifted from widget 855: background, corners, dividers, close
     * button and title. Components #0-#13 are the frame; the rest of 855 is its specific content
     * and is left behind.
     *
     * @param src855 the full text of 855.toml
     */
    public static String frameFrom855(String src855, int id) {
        TomlFile src = TomlFile.parse(src855);
        StringBuilder out = new StringBuilder("root = " + id + "\n");
        for (TomlFile.Block b : src.blocks) {
            if (b.id > FRAME_LAST) continue;
            // Retitle the frame so a new window does not claim to be the one
            // it was cloned from.
            out.append(
                    b.id == FRAME_TITLE
                            ? b.text.replaceAll("text = \".*\"", "text = \"New Interface\"")
                            : b.text);
        }
        return out.toString();
    }

    /**
     * A copy of another widget under a new id.
     *
     * <p>Every component id is kept exactly as it was - that is the point of a duplicate: the
     * layout, and any server code written against those ids, stay valid. Only the {@code root =
     * <id>} line in the preamble names the widget, so that is the single line rewritten.
     */
    public static String duplicate(String sourceText, int id) {
        return sourceText.matches("(?s).*^root\\s*=\\s*\\d+.*")
                ? sourceText.replaceFirst("(?m)^root\\s*=\\s*\\d+", "root = " + id)
                : "root = " + id + "\n" + sourceText;
    }
}
