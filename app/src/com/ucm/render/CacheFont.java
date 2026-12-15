package com.ucm.render;

import com.ucm.cache.Container;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/**
 * One of the game's own bitmap fonts, drawn as the client draws it.
 *
 * <p>Not a lookalike: a system font at a guessed size puts the letters in different places, which
 * is wrong for anything being lined up against a screenshot. This reads the real thing.
 *
 * <h2>Where a font lives</h2>
 *
 * <p>In three places at once, which is why nothing had assembled one before:
 *
 * <ul>
 *   <li>the glyphs are 256 pngs in {@code sprite/<id>/}, one per character code, each cropped to
 *       its own ink;
 *   <li>where each of those sits relative to the pen is in the {@code meta.toml} beside them, as
 *       the sprite offsets;
 *   <li>how far the pen then moves is in {@code binary/13/<id>.bin} - the advance table, which is
 *       not derivable from the pngs because a cropped glyph is narrower than the space it occupies.
 * </ul>
 *
 * <p>Glyphs are decoded on demand. A line of text touches a couple of dozen of the 256, and reading
 * all of them for every font would cost more than every other thing the login editor does put
 * together.
 */
public final class CacheFont {

    /** The font sprite ids, by the name the cache stores them under. */
    public static final int SMALL = 494; // p11_full

    public static final int REGULAR = 495; // p12_full
    public static final int BOLD = 496; // b12_full
    public static final int QUILL = 497; // q8_full

    /** The index holding the advance tables. */
    private static final int METRICS_INDEX = com.ucm.cache.CacheIndex.FONTS;

    /** A font covers one byte's worth of characters (Latin-1); a code above that is cut to it. */
    public static final int CHARACTERS = 1 << Byte.SIZE;

    private static final int LAST_CHARACTER = CHARACTERS - 1;

    private final int id;
    private final Path[] spriteDirs;

    /** How far the pen moves after each character. */
    private final int[] advance = new int[CHARACTERS];

    /** Where each glyph's ink sits relative to the pen. */
    private final int[] offsetX = new int[CHARACTERS];

    private final int[] offsetY = new int[CHARACTERS];

    /** Decoded glyphs, nulls included, so a blank is looked up once. */
    private final Map<Integer, BufferedImage> glyphs = new HashMap<>();

    /** Tallest ink in the font, for centring a line vertically. */
    private final int height;

    /**
     * How far apart the client sets lines when a text has a line height of 0: the font's ascent,
     * from its metrics. Until those are read, the cell height.
     */
    private int ascent;

    private CacheFont(int id, Path[] spriteDirs, int height) {
        this.id = id;
        this.spriteDirs = spriteDirs;
        this.height = height;
        this.ascent = height;
    }

    /** The name a person would call this font. */
    public static String nameOf(int id) {
        switch (id) {
            case SMALL:
                return "small";
            case REGULAR:
                return "regular";
            case BOLD:
                return "bold";
            case QUILL:
                return "quill";
            default:
                return String.valueOf(id);
        }
    }

    public int id() {
        return id;
    }

    public int height() {
        return height;
    }

    public int ascent() {
        return ascent;
    }

    /** Cached per cache and font, because a font is read once and used a lot. */
    private static final Map<String, CacheFont> LOADED = new HashMap<>();

    /**
     * Reads a font out of a cache, or null when it is not there.
     *
     * <p>Null rather than a fallback: a caller that gets a stand-in font cannot tell it is
     * measuring the wrong thing, and measuring is the whole point.
     */
    public static synchronized CacheFont load(Path tomlRoot, int id) {
        if (tomlRoot == null) {
            return null;
        }
        String key = tomlRoot + "|" + id;
        if (LOADED.containsKey(key)) {
            return LOADED.get(key);
        }
        CacheFont font = read(tomlRoot, id);
        LOADED.put(key, font);
        return font;
    }

    /** Forgets what has been read, for when the cache has been written to. */
    public static synchronized void forget() {
        LOADED.clear();
    }

    private static CacheFont read(Path tomlRoot, int id) {
        Path[] dirs = com.ucm.cache.Sprites.dirs(tomlRoot);
        int[] sizes = spriteSize(dirs, id);
        if (sizes == null) {
            return null;
        }
        CacheFont font = new CacheFont(id, dirs, sizes[1]);
        if (!font.readAdvances(tomlRoot) || !font.readOffsets(dirs)) {
            return null;
        }
        return font;
    }

    /** The font's declared cell size, which also says the font exists. */
    private static int[] spriteSize(Path[] dirs, int id) {
        for (Path dir : dirs) {
            Path meta = dir.resolve(String.valueOf(id)).resolve("meta.toml");
            if (!Files.isRegularFile(meta)) {
                continue;
            }
            try {
                for (String line : Files.readAllLines(meta)) {
                    String text = line.trim();
                    if (!text.startsWith("size")) {
                        continue;
                    }
                    int open = text.indexOf('[');
                    int close = text.indexOf(']');
                    if (open < 0 || close < open) {
                        continue;
                    }
                    String[] parts = text.substring(open + 1, close).split(",");
                    return new int[] {
                        Integer.parseInt(parts[0].trim()), Integer.parseInt(parts[1].trim())
                    };
                }
            } catch (IOException | RuntimeException e) {
                return null;
            }
        }
        return null;
    }

    /**
     * The advance table.
     *
     * <p>256 bytes, one per character. Without it a cropped {@code i} and a cropped {@code W} would
     * advance by their own ink widths and the line would come out squeezed and unevenly spaced.
     */
    private boolean readAdvances(Path tomlRoot) {
        for (Path dir : com.ucm.toml.Layers.dirs(tomlRoot, "binary")) {
            Path bin = dir.resolve(String.valueOf(METRICS_INDEX)).resolve(id + ".bin");
            if (!Files.isRegularFile(bin)) {
                continue;
            }
            try {
                byte[] payload = Container.payload(Files.readAllBytes(bin));
                byte[][] files = Container.files(payload, Container.fileCount(bin));
                byte[] table = files[0];
                for (int c = 0; c < CHARACTERS && c < table.length; c++) {
                    advance[c] = Byte.toUnsignedInt(table[c]);
                }
                if (table.length == CHARACTERS + 1) {
                    // The plain layout ends with the ascent. A kerned font's table runs on and
                    // keeps its line spacing elsewhere: that one keeps the cell height.
                    ascent = Byte.toUnsignedInt(table[CHARACTERS]);
                }
                return true;
            } catch (IOException | RuntimeException e) {
                // Try the layer below rather than losing the font to one bad copy.
            }
        }
        return false;
    }

    /** One glyph's row in a sprite meta: [<index>, [<x>, <y>]]. */
    private static final java.util.regex.Pattern ROW =
            java.util.regex.Pattern.compile(
                    "\\[\\s*(\\d+)\\s*,\\s*\\[\\s*(-?\\d+)\\s*,\\s*(-?\\d+)\\s*\\]\\s*\\]");

    /**
     * Per-glyph ink offsets, from the sprite meta beside the pngs.
     *
     * <p>Read as rows wherever they stand: a TOML dump writes one a line, a packed cache's view
     * ({@code PackedView}) all on one line. Read a line at a time, the view's fonts had no rows,
     * and the Login Screen Editor said "font bold is not in this cache" of a cache that has it
     * (2026-11-28).
     */
    private boolean readOffsets(Path[] dirs) {
        for (Path dir : dirs) {
            Path meta = dir.resolve(String.valueOf(id)).resolve("meta.toml");
            if (!Files.isRegularFile(meta)) {
                continue;
            }
            try {
                String text = Files.readString(meta);
                int sprites = text.indexOf("sprites");
                if (sprites < 0) {
                    continue;
                }
                int seen = 0;
                // The index is the character code, so rows are not assumed to be in order.
                java.util.regex.Matcher m = ROW.matcher(text.substring(sprites));
                while (m.find()) {
                    int c = Integer.parseInt(m.group(1));
                    if (c < 0 || c > LAST_CHARACTER) {
                        continue;
                    }
                    offsetX[c] = Integer.parseInt(m.group(2));
                    offsetY[c] = Integer.parseInt(m.group(3));
                    seen++;
                }
                return seen > 0;
            } catch (IOException | RuntimeException e) {
                return false;
            }
        }
        return false;
    }

    /** One glyph, decoded the first time it is asked for. */
    private BufferedImage glyph(int c) {
        if (glyphs.containsKey(c)) {
            return glyphs.get(c);
        }
        BufferedImage img = com.ucm.cache.Sprites.png(spriteDirs, id, c);
        glyphs.put(c, img);
        return img;
    }

    // --- for drawing somewhere else ---------------------------------------------
    //
    // The desktop shell draws interface text in the page, from these. Read-only
    // views of what draw() itself uses, so the two cannot disagree.

    /** How far the pen moves after character {@code c}. */
    public int advance(int c) {
        return advance[c & LAST_CHARACTER];
    }

    /** Where character {@code c}'s ink sits relative to the pen, x then y. */
    public int[] offset(int c) {
        return new int[] {offsetX[c & LAST_CHARACTER], offsetY[c & LAST_CHARACTER]};
    }

    /** Character {@code c}'s glyph, white ink on nothing, or null for a blank. */
    public BufferedImage glyphImage(int c) {
        return glyph(c & LAST_CHARACTER);
    }

    /** How wide a string is, in pixels, using the real advances. */
    public int width(String text) {
        if (text == null) {
            return 0;
        }
        int total = 0;
        for (int i = 0; i < text.length(); i++) {
            total += advance[text.charAt(i) & LAST_CHARACTER];
        }
        return total;
    }

    /**
     * Draws a string with its top-left at {@code x, y}.
     *
     * <p>Recoloured rather than drawn as-is: a glyph png is white ink on nothing, and the client
     * tints it. Drawing the png untouched would give white text whatever colour was asked for.
     */
    public void draw(Graphics2D g, String text, int x, int y, Color colour) {
        if (text == null || text.isEmpty()) {
            return;
        }
        int pen = x;
        for (int i = 0; i < text.length(); i++) {
            int c = text.charAt(i) & LAST_CHARACTER;
            BufferedImage glyph = glyph(c);
            if (glyph != null) {
                g.drawImage(tint(glyph, colour), pen + offsetX[c], y + offsetY[c], null);
            }
            pen += advance[c];
        }
    }

    /**
     * The same, with the drop shadow the title screen uses.
     *
     * <p>One pixel down and right in black, then the text over it. Without it light text on this
     * background is close to unreadable, which is why the client does it and why a preview without
     * it looks wrong even when every letter is in the right place.
     */
    public void drawShadowed(Graphics2D g, String text, int x, int y, Color colour) {
        draw(g, text, x + 1, y + 1, Color.BLACK);
        draw(g, text, x, y, colour);
    }

    /** Tinted glyphs, so a line of text is not recoloured letter by letter. */
    private final Map<Long, BufferedImage> tinted = new HashMap<>();

    private BufferedImage tint(BufferedImage glyph, Color colour) {
        long key =
                ((long) System.identityHashCode(glyph) << Integer.SIZE)
                        | Integer.toUnsignedLong(colour.getRGB());
        BufferedImage cached = tinted.get(key);
        if (cached != null) {
            return cached;
        }
        BufferedImage out =
                new BufferedImage(glyph.getWidth(), glyph.getHeight(), BufferedImage.TYPE_INT_ARGB);
        int rgb = colour.getRGB();
        for (int y = 0; y < glyph.getHeight(); y++) {
            for (int x = 0; x < glyph.getWidth(); x++) {
                out.setRGB(x, y, Rgb.withAlpha(rgb, Rgb.alpha(glyph.getRGB(x, y))));
            }
        }
        tinted.put(key, out);
        return out;
    }
}
