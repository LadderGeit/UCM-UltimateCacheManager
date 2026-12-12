package com.ucm.toml;

import com.ucm.item.RsHsl;
import com.ucm.render.Rgb;

import java.awt.Color;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Real ground colours, from {@code 0_jagex/tile/underlay.toml} and {@code overlay.toml}.
 *
 * <p>Without these a surface view has to invent colours from ids, which produces a map where stone
 * is green and lava is pink - decorative, and useless for recognising where you are. The cache
 * already stores the answer.
 *
 * <p>Underlays are a bare {@code id = rgb}. Overlays are a table and may carry only a texture, in
 * which case there is no flat colour to show and the caller should fall back to the underlay rather
 * than paint something invented.
 */
public final class FloorColours {

    private static final Pattern UNDERLAY = Pattern.compile("^(\\d+)\\s*=\\s*(-?\\d+)\\s*$");
    private static final Pattern OVERLAY = Pattern.compile("^(\\d+)\\s*=\\s*\\{(.*)}\\s*$");
    private static final Pattern FIELD = Pattern.compile("(\\w+)\\s*=\\s*(-?\\d+)");

    private final Map<Integer, Color> underlays = new HashMap<>();
    private final Map<Integer, Color> overlays = new HashMap<>();
    private final Map<Integer, Integer> overlayTextures = new HashMap<>();

    /**
     * What the client's <em>map</em> paints an overlay, which is not always its flat colour.
     *
     * <p>Kept apart from {@link #overlays} on purpose. The map has to answer with something for
     * every overlay, so for a texture-only one it uses the texture's average. The surface view must
     * not: it draws the real texture, and it reads a null flat colour as "this overlay has no
     * colour of its own", which is what stops it painting the average over the half of a shaped
     * tile the texture does not cover.
     */
    private final Map<Integer, Color> mapColours = new HashMap<>();

    /**
     * Each texture's average colour, packed 6/3/7, by texture id.
     *
     * <p>Layered, unlike the two tile tables: this cache has no patched underlay or overlay file,
     * but it does patch textures, and the packed cache the client reads is built from the merged
     * result.
     */
    private final Map<Integer, Integer> textureAverages = new HashMap<>();

    /** Overlays with no flat colour of their own - see {@link #overlayIsTextureOnly}. */
    private final java.util.Set<Integer> flatless = new java.util.HashSet<>();

    /** Every overlay id the table has, coloured or not: what a tile may be given. */
    private final java.util.SortedSet<Integer> overlayIds = new java.util.TreeSet<>();

    /**
     * Loads both tables given any file inside the cache's toml tree. Missing files are not an error
     * - the surface view simply has nothing to show, which is better than refusing to open a
     * region.
     */
    public static FloorColours near(Path anyFileInTomlTree) {
        FloorColours colours = new FloorColours();
        Path tomlRoot = findTomlRoot(anyFileInTomlTree);
        if (tomlRoot == null) {
            return colours;
        }
        // Textures first: an overlay's colour is taken from its texture where it
        // has one, so the table has to be there before the overlays are read.
        for (String layer : Layers.under(tomlRoot)) {
            colours.readTextures(
                    tomlRoot.resolve(layer).resolve("texture").resolve("texture.toml"));
        }
        String stock = Layers.stock(tomlRoot);
        Path tiles =
                stock == null ? tomlRoot.resolve("tile") : tomlRoot.resolve(stock).resolve("tile");
        colours.readUnderlays(tiles.resolve("underlay.toml"));
        colours.readOverlays(tiles.resolve("overlay.toml"));
        return colours;
    }

    /** Walks up looking for the {@code toml} directory the layers live under. */
    private static Path findTomlRoot(Path from) {
        for (Path at = from; at != null; at = at.getParent()) {
            if (at.getFileName() != null && at.getFileName().toString().equals("toml")) {
                return at;
            }
        }
        return null;
    }

    private void readUnderlays(Path file) {
        for (String line : lines(file)) {
            Matcher m = UNDERLAY.matcher(line.trim());
            if (m.matches()) {
                underlays.put(Integer.parseInt(m.group(1)), rgb(Integer.parseInt(m.group(2))));
            }
        }
    }

    /**
     * The average colour of every texture, from {@code texture/texture.toml}.
     *
     * <p>The dumper did not recognise the field and numbered it by position, so it is written as
     * {@code idk_0}. It is the one the client's {@code getAverageTextureRGB} returns, and despite
     * that name it holds a packed 6/3/7 <em>hsl</em>, not an rgb - which is why comparing it
     * against the sprites' real rgb averages found no relationship.
     */
    private void readTextures(Path file) {
        for (String line : lines(file)) {
            Matcher m = OVERLAY.matcher(line.trim());
            if (!m.matches()) {
                continue;
            }
            Matcher f = FIELD.matcher(m.group(2));
            while (f.find()) {
                if (f.group(1).equals("idk_0")) {
                    // Later layers overwrite earlier ones, an id at a time.
                    textureAverages.put(Integer.parseInt(m.group(1)), Integer.parseInt(f.group(2)));
                }
            }
        }
    }

    private void readOverlays(Path file) {
        for (String line : lines(file)) {
            Matcher m = OVERLAY.matcher(line.trim());
            if (!m.matches()) {
                continue;
            }
            Integer primary = null;
            Integer secondary = null;
            Integer texture = null;
            Matcher f = FIELD.matcher(m.group(2));
            while (f.find()) {
                int value = Integer.parseInt(f.group(2));
                switch (f.group(1)) {
                    case "primary" -> primary = value;
                    case "secondary" -> secondary = value;
                    case "texture" -> texture = value;
                    default -> {}
                }
            }
            int id = Integer.parseInt(m.group(1));
            overlayIds.add(id);
            // The client's order, and it is not "primary, else secondary". It
            // takes a colour from the texture where there is one and from the
            // primary otherwise, dims that, and then lets a secondary overwrite
            // the result outright - undimmed.
            //
            // A texture beats the primary even when the overlay carries both,
            // and the primary is not so much as looked at in that case. Overlay
            // 371 is one: its flat colour is a dark grey-brown, its texture
            // averages to #5F5F58, and the client paints the second one.
            //
            // Overlay 47 is primary #282828 with secondary black, and 57 a mid
            // green with a near-white secondary; taking primary paints both of
            // those the wrong colour entirely.
            // The overlay's own flat colour: no texture involved, so a
            // texture-only overlay has none and the surface view is told so.
            Color flat = usable(primary) ? dimmed(primary) : null;
            // And what the map paints, where a texture answers ahead of the
            // primary and is not consulted at all when one is present.
            Color drawn = texture != null ? fromTexture(texture) : null;
            if (drawn == null && usable(primary)) {
                drawn = dimmed(primary);
            }
            if (secondary != null) {
                // Through hsl and back, not the stored rgb. The client packs the
                // secondary into hsl and converts it out again, and both steps
                // truncate, so the colour it draws is a unit or two off the one
                // in the cache.
                flat = plain(secondary);
                drawn = flat;
            }
            if (flat != null) {
                overlays.put(id, flat);
            }
            if (drawn != null) {
                mapColours.put(id, drawn);
            }
            // Recorded before the texture filled a colour in, so this still
            // means "carries no flat colour of its own".
            if (secondary == null && !usable(primary)) {
                flatless.add(id);
            }
            if (texture != null) {
                overlayTextures.put(id, texture);
            }
        }
    }

    private static Iterable<String> lines(Path file) {
        try {
            return Files.readAllLines(file, StandardCharsets.UTF_8);
        } catch (Exception ex) {
            return java.util.List.of();
        }
    }

    /**
     * Magenta is not a colour here, it is "this overlay has no flat colour - render it from its
     * texture". 106 of the 436 overlays use it, so taking it literally paints a quarter of the
     * world bright pink.
     */
    private static final int NO_COLOUR = 0xFF00FF;

    /**
     * Only magenta is rejected. Black is kept: overlay 36 is the wilderness lava floor and really
     * is near-black, so treating zero as "unset" turns a lava field into grass. The orange in it
     * comes from the overlay's texture, which this class does not read yet.
     */
    private static boolean usable(Integer packed) {
        return packed != null && (packed & Rgb.MASK) != NO_COLOUR;
    }

    private static Color rgb(int packed) {
        return new Color(packed & Rgb.MASK);
    }

    /**
     * An overlay's own colour, dimmed the way the client dims it.
     *
     * <p>{@code MapImageDumper.adjustHSLListness0} takes an overlay's lightness to 89.8% of itself
     * before drawing. Nothing else on the map does - not underlays, and not a secondary colour - so
     * leaving it out made overlays exactly 1/0.898 too bright, and only overlays. That is a ninth,
     * which is a shade rather than a colour: it looks like a rendering choice until it is measured
     * against the client, where a tile the client draws at 61 came out at 68.
     *
     * <p>Done in hsl, not by scaling rgb, because lightness is what the client scales; the two
     * agree only for greys.
     */
    private static final double OVERLAY_DIM = 0.898;

    /** The client keeps a dimmed lightness at least this dark-but-not-black. */
    private static final int MIN_LIGHTNESS = 2;

    private static Color dimmed(int packed) {
        int[] hsl = com.ucm.render.JagexHsl.overlayHsl(packed & Rgb.MASK);
        int light = dim(hsl[2]);
        return new Color(com.ucm.render.JagexHsl.toRgb(hsl[0], hsl[1], light));
    }

    /**
     * An overlay's colour taken from its texture, as the client takes it.
     *
     * <p>The stored average is packed 6/3/7, so each field is widened to the 8/8/8 the rest of this
     * works in before the same 0.898 dimming a flat primary gets. Null when the texture is not in
     * the table, which leaves the primary to answer - the client would paint near-black there
     * instead, but that is its behaviour for a cache missing a texture it references, not something
     * to reproduce.
     */
    private Color fromTexture(int texture) {
        Integer packed = textureAverages.get(texture);
        if (packed == null) {
            return null;
        }
        int hsl = packed;
        int hue = widen(RsHsl.hue(hsl), RsHsl.HUE_BITS);
        int sat = widen(RsHsl.saturation(hsl), RsHsl.SATURATION_BITS);
        int light = dim(widen(RsHsl.lightness(hsl), RsHsl.LIGHTNESS_BITS));
        return new Color(com.ucm.render.JagexHsl.toRgb(hue, sat, light));
    }

    /** A packed hsl field widened to a byte's range. */
    private static int widen(int field, int bits) {
        return field << Byte.SIZE - bits;
    }

    /** A lightness dimmed as the client dims an overlay's. */
    private static int dim(int lightness) {
        return Math.max(MIN_LIGHTNESS, Math.min(Rgb.CHANNEL_MAX, (int) (lightness * OVERLAY_DIM)));
    }

    /** The same trip through hsl, without the dimming a primary gets. */
    private static Color plain(int packed) {
        int[] hsl = com.ucm.render.JagexHsl.overlayHsl(packed & Rgb.MASK);
        return new Color(com.ucm.render.JagexHsl.toRgb(hsl[0], hsl[1], hsl[2]));
    }

    public Color underlay(int id) {
        return underlays.get(id);
    }

    public Color overlay(int id) {
        return overlays.get(id);
    }

    /**
     * The texture an overlay paints itself with, or -1 for a flat colour.
     *
     * <p>This is where the missing colour went. An overlay that stores magenta is saying "I have no
     * flat colour, use my texture" - a quarter of them do - and until now that meant falling back
     * to the underlay and losing the surface entirely. It is also why the lava field reads as flat
     * black: its colour really is near-black, and all of the orange lives in the texture.
     */
    /**
     * The colour the client's map paints this overlay, or null for none.
     *
     * <p>For the flat map only. Everything drawing in three dimensions wants {@link #overlay},
     * which answers null where an overlay has nothing but a texture rather than standing in for it
     * with an average.
     */
    public Color overlayMap(int id) {
        return mapColours.get(id);
    }

    public int overlayTexture(int id) {
        Integer t = overlayTextures.get(id);
        return t == null ? -1 : t;
    }

    /** True when the overlay has a texture and no flat colour of its own. */
    public boolean overlayIsTextureOnly(int id) {
        return flatless.contains(id) && overlayTextures.containsKey(id);
    }

    /**
     * True when the overlay covers a tile but has nothing to paint it with.
     *
     * <p>Two of this cache's 436 are like this: the magenta "no colour" sentinel, no texture and no
     * secondary. The client still lets them cover the tile and then draws nothing, so the tile
     * comes out as a hole rather than as the ground underneath - which is the one case where "no
     * colour here" and "fall back to the underlay" are different answers.
     */
    public boolean overlayIsColourless(int id) {
        return flatless.contains(id) && !overlayTextures.containsKey(id);
    }

    /** Every underlay id, in order. */
    public java.util.SortedSet<Integer> underlayIds() {
        return new java.util.TreeSet<>(underlays.keySet());
    }

    /** Every overlay id, in order, including those with no colour of their own. */
    public java.util.SortedSet<Integer> overlayIds() {
        return new java.util.TreeSet<>(overlayIds);
    }

    public boolean loaded() {
        return !underlays.isEmpty() || !overlays.isEmpty();
    }

    public int count() {
        return underlays.size() + overlays.size();
    }
}
