package com.ucm.render;

import com.ucm.toml.Layout;
import com.ucm.toml.Listeners;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * What some of the game's client scripts draw into a component, so the Interface Editor can show a
 * window frame or a stone button the way the game does instead of an empty layer.
 *
 * <p>These scripts make their artwork at runtime ({@code cc_create}): the file holds only an empty
 * layer and a hook like {@code on_load = "93(id)"}. Nothing here runs a script. Each one this knows
 * is ported from its disassembly (revision 241's cache, read 2026-12-14 with RuneLite's
 * disassembler), call for call: a {@link Piece} is one {@code cc_create} with the position, size,
 * graphic and tiling the script gives it, in the order it creates them, which is the order the
 * client draws them. Any other script is left undrawn and the editor says so.
 */
public final class ScriptDrawings {

    /** The cs2 position and size modes, by the names the files use. */
    private static final String MIN = "Min", CENTER = "Center", MAX = "Max";

    private static final String ABS = "Abs", MINUS = "Minus";

    /** One thing a script creates, relative to the component it draws into. */
    public record Piece(
            int x,
            int y,
            int w,
            int h,
            Integer sprite,
            boolean tiling,
            String text,
            Integer font,
            Integer colour,
            boolean shadowed,
            Integer hoverSprite) {

        static Piece graphic(int[] box, int sprite, boolean tiling) {
            return new Piece(
                    box[0], box[1], box[2], box[3], sprite, tiling, null, null, null, false, null);
        }

        Piece withHover(int sprite) {
            return new Piece(x, y, w, h, this.sprite, tiling, text, font, colour, shadowed, sprite);
        }
    }

    /**
     * Script 98: {@code cc_create} a graphic, then 6388 sets its position, size, graphic and
     * tiling. Every script here makes its pieces through it.
     */
    private static int[] place(
            int parentW,
            int parentH,
            int x,
            int y,
            String xMode,
            String yMode,
            int w,
            int h,
            String wMode,
            String hMode) {
        int pw = Layout.layoutSize(w, wMode, parentW), ph = Layout.layoutSize(h, hMode, parentH);
        return new int[] {
            Layout.layoutPos(x, xMode, parentW, pw), Layout.layoutPos(y, yMode, parentH, ph), pw, ph
        };
    }

    // --- the stone button: 93, 772 and 97 --------------------------------------------------

    /**
     * A stone button's artwork: a tiled middle, then four corners and four tiled edges, each this
     * many pixels thick.
     */
    private static final int STONE_EDGE = 9;

    /** One stone button look, as scripts 134, 198 and 208 draw it: the middle, then the edges. */
    private record Stone(
            int middle,
            int topLeft,
            int topRight,
            int bottomLeft,
            int bottomRight,
            int left,
            int top,
            int right,
            int bottom) {}

    /** 93 calls 134, what the game puts on a stone button when it opens. */
    private static final Stone STONE = new Stone(297, 913, 914, 915, 916, 917, 918, 919, 920);

    /** 772, the mouse-over script, calls 198: a darker stone. */
    private static final Stone STONE_UNDER_MOUSE =
            new Stone(897, 921, 922, 923, 924, 925, 926, 927, 928);

    /** 97, the mouse-leave script, calls 208: a lighter stone than 93's. */
    private static final Stone STONE_AFTER_MOUSE =
            new Stone(1040, 929, 930, 931, 932, 933, 934, 935, 936);

    /** The middle is inset by one pixel on every side: {@code size(2, 2, minus, minus)}. */
    private static final int STONE_INSET = 2;

    private static List<Piece> stone(Stone s, int w, int h) {
        int e = STONE_EDGE, far = 2 * STONE_EDGE;
        List<Piece> out = new ArrayList<>();
        out.add(
                stoneBit(
                        w,
                        h,
                        s.middle,
                        0,
                        0,
                        CENTER,
                        CENTER,
                        STONE_INSET,
                        STONE_INSET,
                        MINUS,
                        MINUS));
        out.add(stoneBit(w, h, s.topLeft, 0, 0, MIN, MIN, e, e, ABS, ABS));
        out.add(stoneBit(w, h, s.topRight, w - e, 0, MIN, MIN, e, e, ABS, ABS));
        out.add(stoneBit(w, h, s.bottomLeft, 0, h - e, MIN, MIN, e, e, ABS, ABS));
        out.add(stoneBit(w, h, s.bottomRight, w - e, h - e, MIN, MIN, e, e, ABS, ABS));
        out.add(stoneBit(w, h, s.left, 0, e, MIN, MIN, e, h - far, ABS, ABS));
        out.add(stoneBit(w, h, s.top, e, 0, MIN, MIN, w - far, e, ABS, ABS));
        out.add(stoneBit(w, h, s.right, w - e, e, MIN, MIN, e, h - far, ABS, ABS));
        out.add(stoneBit(w, h, s.bottom, e, h - e, MIN, MIN, w - far, e, ABS, ABS));
        return out;
    }

    /** Every piece of 134, 198 and 208 tiles, corners included. */
    private static Piece stoneBit(
            int w,
            int h,
            int sprite,
            int x,
            int y,
            String xMode,
            String yMode,
            int pw,
            int ph,
            String wMode,
            String hMode) {
        return Piece.graphic(place(w, h, x, y, xMode, yMode, pw, ph, wMode, hMode), sprite, true);
    }

    // --- the steel window frame: 227 --------------------------------------------------------

    /** 228's pieces with no flags set, which is how 227 calls it. */
    private static final int FRAME_MIDDLE = 297;

    private static final int FRAME_TOP_LEFT = 310,
            FRAME_TOP_RIGHT = 311,
            FRAME_BOTTOM_LEFT = 312,
            FRAME_BOTTOM_RIGHT = 313;
    private static final int FRAME_CORNER_W = 25, FRAME_CORNER_H = 30;
    private static final int FRAME_LEFT = 172,
            FRAME_RIGHT = 315,
            FRAME_TOP = 314,
            FRAME_BOTTOM = 173;

    /** The edges are this thick and start this far outside the box, which clips them. */
    private static final int FRAME_EDGE = 36, FRAME_EDGE_OUT = -15;

    /** How much shorter than the box the side edges are, and the top and bottom ones. */
    private static final int FRAME_SIDE_SHORT = 60, FRAME_TOP_SHORT = 50;

    /** The title: font 496 (bold), 0xFF981F with a shadow, centred in a band 24 high. */
    private static final int TITLE_FONT = 496, TITLE_COLOUR = 0xFF981F;

    private static final int TITLE_Y = 6, TITLE_SHORT = 12, TITLE_H = 24;

    /** The line under the title: 35 - 21 down, 10 shorter than the box, 26 high. */
    private static final int DIVIDER = 2546,
            DIVIDER_Y = 35 - 21,
            DIVIDER_SHORT = 10,
            DIVIDER_H = 26;

    /**
     * The close button and its lit graphic (script 229 swaps them under the mouse), 3 in from the
     * right and 6 down. On mobile 228 uses a bigger one; the editor shows the desktop client's.
     */
    private static final int CLOSE = 535, CLOSE_LIT = 536;

    private static final int CLOSE_RIGHT = 3, CLOSE_Y = 6, CLOSE_W = 26, CLOSE_H = 23;

    private static List<Piece> frame(String title, int w, int h) {
        List<Piece> out = new ArrayList<>();
        out.add(
                Piece.graphic(
                        place(w, h, 0, 0, CENTER, CENTER, STONE_INSET, STONE_INSET, MINUS, MINUS),
                        FRAME_MIDDLE,
                        true));
        int[] band = place(w, h, 0, TITLE_Y, CENTER, MIN, TITLE_SHORT, TITLE_H, MINUS, ABS);
        out.add(
                new Piece(
                        band[0],
                        band[1],
                        band[2],
                        band[3],
                        null,
                        false,
                        title == null ? "" : title,
                        TITLE_FONT,
                        TITLE_COLOUR,
                        true,
                        null));
        int cw = FRAME_CORNER_W, ch = FRAME_CORNER_H;
        out.add(Piece.graphic(place(w, h, 0, 0, MIN, MIN, cw, ch, ABS, ABS), FRAME_TOP_LEFT, true));
        out.add(
                Piece.graphic(
                        place(w, h, 0, 0, MAX, MIN, cw, ch, ABS, ABS), FRAME_TOP_RIGHT, true));
        out.add(
                Piece.graphic(
                        place(w, h, 0, 0, MIN, MAX, cw, ch, ABS, ABS), FRAME_BOTTOM_LEFT, true));
        out.add(
                Piece.graphic(
                        place(w, h, 0, 0, MAX, MAX, cw, ch, ABS, ABS), FRAME_BOTTOM_RIGHT, true));
        int t = FRAME_EDGE, o = FRAME_EDGE_OUT;
        out.add(
                Piece.graphic(
                        place(w, h, o, 0, MIN, CENTER, t, FRAME_SIDE_SHORT, ABS, MINUS),
                        FRAME_LEFT,
                        true));
        out.add(
                Piece.graphic(
                        place(w, h, o, 0, MAX, CENTER, t, FRAME_SIDE_SHORT, ABS, MINUS),
                        FRAME_RIGHT,
                        true));
        out.add(
                Piece.graphic(
                        place(w, h, 0, o, CENTER, MIN, FRAME_TOP_SHORT, t, MINUS, ABS),
                        FRAME_TOP,
                        true));
        out.add(
                Piece.graphic(
                        place(w, h, 0, o, CENTER, MAX, FRAME_TOP_SHORT, t, MINUS, ABS),
                        FRAME_BOTTOM,
                        true));
        out.add(
                Piece.graphic(
                        place(
                                w,
                                h,
                                0,
                                DIVIDER_Y,
                                CENTER,
                                MIN,
                                DIVIDER_SHORT,
                                DIVIDER_H,
                                MINUS,
                                ABS),
                        DIVIDER,
                        true));
        out.add(
                Piece.graphic(
                                place(
                                        w,
                                        h,
                                        CLOSE_RIGHT,
                                        CLOSE_Y,
                                        MAX,
                                        MIN,
                                        CLOSE_W,
                                        CLOSE_H,
                                        ABS,
                                        ABS),
                                CLOSE,
                                true)
                        .withHover(CLOSE_LIT));
        return out;
    }

    // --- the scripts --------------------------------------------------------------------------

    private static final int WINDOW_FRAME = 227,
            STONE_BUTTON = 93,
            STONE_BUTTON_UNDER_MOUSE = 772,
            STONE_BUTTON_AFTER_MOUSE = 97;

    /** What each known script is, for the Properties panel. */
    private static final Map<Integer, String> LABELS =
            Map.of(
                    WINDOW_FRAME, "window frame, title and close button",
                    STONE_BUTTON, "stone button",
                    STONE_BUTTON_UNDER_MOUSE, "stone button, under the mouse",
                    STONE_BUTTON_AFTER_MOUSE, "stone button, after the mouse leaves");

    private ScriptDrawings() {}

    /** What a script this knows draws, in a few words; null for one it does not know. */
    public static String label(int script) {
        return LABELS.get(script);
    }

    /** The title argument 227 passes on: its second, after {@code id}. */
    private static final int TITLE_ARG = 1;

    /**
     * What {@code hook} draws into a component {@code w} by {@code h}, or null when this does not
     * know its script.
     */
    public static List<Piece> draw(Listeners.Hook hook, int w, int h) {
        return switch (hook.script()) {
            case WINDOW_FRAME -> frame(hook.text(TITLE_ARG), w, h);
            case STONE_BUTTON -> stone(STONE, w, h);
            case STONE_BUTTON_UNDER_MOUSE -> stone(STONE_UNDER_MOUSE, w, h);
            case STONE_BUTTON_AFTER_MOUSE -> stone(STONE_AFTER_MOUSE, w, h);
            default -> null;
        };
    }
}
