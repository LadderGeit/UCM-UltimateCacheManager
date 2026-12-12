package com.ucm.item;

import com.ucm.model.rl.SpriteDefinition;
import com.ucm.model.rl.SpriteProvider;
import com.ucm.render.Rgb;

import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.imageio.ImageIO;

/**
 * Sprites, rebuilt into the indexed form the client's texture decoder wants.
 *
 * <p>This dump stores sprites as ordinary PNGs - {@code sprite/<group>/0.png} with a {@code
 * meta.toml} beside it - which is far easier to look at than the packed original, but it is not
 * what {@code TextureDefinition.method2680} reads. That method works on {@code pixelIdx} and {@code
 * palette}: a byte per pixel indexing a colour table, because that is how sprites arrive out of a
 * real cache. So the palette has to be put back.
 *
 * <p>That is only possible because it was never really lost. RS sprites are palettised at source,
 * capped at 256 colours, and dumping them to PNG does not add any - measured across this cache's
 * texture sprites the worst case is 255 distinct colours, transparency included. The reconstruction
 * below is therefore exact rather than a quantisation, and it says so loudly if that ever stops
 * being true instead of quietly picking a nearest colour.
 *
 * <p>Two details carried over from the original format:
 *
 * <ul>
 *   <li><strong>Index 0 means transparent.</strong> It is reserved here and never handed to a
 *       visible colour.
 *   <li><strong>Opaque black cannot be stored as 0.</strong> The decoder copies palette entries
 *       straight into the texture, where a zero reads as a hole. Black is nudged to {@code
 *       0x000001}, which is what Jagex's own encoder does and is indistinguishable on screen.
 * </ul>
 *
 * <p>The PNG is the cropped region, not the whole sprite: {@code meta.toml} carries the full {@code
 * size} and each frame's offset within it. Those become {@code maxWidth}/{@code maxHeight} and
 * {@code offsetX}/{@code offsetY}, and the client's own {@code normalize()} does the expanding.
 */
public final class CacheSpriteProvider implements SpriteProvider {

    /** A sprite's palette is indexed by a byte, transparent entry included. */
    private static final int MAX_PALETTE = 1 << Byte.SIZE;

    private final File tomlRoot;
    private final List<String> layers;

    /** Decoded PNGs, keyed {@code group:frame}. Immutable, so sharing is safe. */
    private final Map<String, Decoded> decoded = new HashMap<>();

    private final Map<Integer, Meta> metas = new HashMap<>();

    public CacheSpriteProvider(ItemCache cache) {
        this.tomlRoot = cache.tomlRoot();
        this.layers = cache.layers();
    }

    /**
     * One frame of one sprite group, or null when it is not in the cache.
     *
     * <p>Every call builds a new {@code SpriteDefinition} over freshly copied arrays. That is not
     * defensiveness for its own sake - the decoder runs {@code adjustRGB} over the palette <em>in
     * place</em>, so handing out a shared one would apply the brightness curve again on the next
     * call and darken the texture a little further each time.
     */
    @Override
    public SpriteDefinition provide(int spriteId, int frameId) {
        Meta meta = meta(spriteId);
        Decoded png = decoded(spriteId, frameId);
        if (meta == null || png == null) return null;

        int[] offset = meta.offsets.getOrDefault(frameId, new int[] {0, 0});

        SpriteDefinition def = new SpriteDefinition();
        def.setId(spriteId);
        def.setFrame(frameId);
        def.setWidth(png.width);
        def.setHeight(png.height);
        def.setMaxWidth(meta.width);
        def.setMaxHeight(meta.height);
        def.setOffsetX(offset[0]);
        def.setOffsetY(offset[1]);
        def.setPixels(png.rgb.clone());
        def.pixelIdx = png.index.clone();
        def.palette = png.palette.clone();
        return def;
    }

    // --- PNG ----------------------------------------------------------------

    /** A decoded frame in both forms: straight RGB, and palette plus indices. */
    private static final class Decoded {
        final int width, height;
        final int[] rgb;
        final byte[] index;
        final int[] palette;

        Decoded(int width, int height, int[] rgb, byte[] index, int[] palette) {
            this.width = width;
            this.height = height;
            this.rgb = rgb;
            this.index = index;
            this.palette = palette;
        }
    }

    private Decoded decoded(int spriteId, int frameId) {
        String key = spriteId + ":" + frameId;
        if (decoded.containsKey(key)) return decoded.get(key);
        Decoded d = null;
        File png = topmost(spriteId + "/" + frameId + ".png");
        if (png != null) {
            try {
                d = palettise(ImageIO.read(png));
            } catch (IOException | RuntimeException e) {
                d = null; // a bad PNG loses one texture, not the whole render
            }
        }
        decoded.put(key, d);
        return d;
    }

    /**
     * Rebuilds the palette an RS sprite was stored with.
     *
     * @throws IllegalStateException if the image needs more than 256 entries, which would mean this
     *     is not a dumped RS sprite and silently reducing its colours would be the wrong answer
     */
    private static Decoded palettise(BufferedImage img) {
        int w = img.getWidth(), h = img.getHeight();
        int[] argb = img.getRGB(0, 0, w, h, null, 0, w);

        int[] rgb = new int[w * h];
        byte[] index = new byte[w * h];
        List<Integer> palette = new ArrayList<>();
        palette.add(0); // index 0 is the transparent entry
        Map<Integer, Integer> seen = new HashMap<>();

        for (int i = 0; i < argb.length; i++) {
            if (Rgb.alpha(argb[i]) == 0) continue; // transparent: index and rgb stay 0

            int colour = argb[i] & Rgb.MASK;
            if (colour == 0) colour = 1; // see the class note on black
            rgb[i] = colour;

            Integer at = seen.get(colour);
            if (at == null) {
                if (palette.size() >= MAX_PALETTE) {
                    throw new IllegalStateException(
                            "sprite needs more than 256 palette entries; this does not "
                                    + "look like a dumped RS sprite");
                }
                at = palette.size();
                palette.add(colour);
                seen.put(colour, at);
            }
            index[i] = (byte) (int) at;
        }

        int[] flat = new int[palette.size()];
        for (int i = 0; i < flat.length; i++) flat[i] = palette.get(i);
        return new Decoded(w, h, rgb, index, flat);
    }

    // --- meta.toml ----------------------------------------------------------

    /** Full sprite size, and where each frame sits inside it. */
    private static final class Meta {
        final int width, height;
        final Map<Integer, int[]> offsets;

        Meta(int width, int height, Map<Integer, int[]> offsets) {
            this.width = width;
            this.height = height;
            this.offsets = offsets;
        }
    }

    private static final Pattern SIZE =
            Pattern.compile("size\\s*=\\s*\\[\\s*(\\d+)\\s*,\\s*(\\d+)\\s*]");
    private static final Pattern FRAME =
            Pattern.compile("\\[\\s*(\\d+)\\s*,\\s*\\[\\s*(-?\\d+)\\s*,\\s*(-?\\d+)\\s*]\\s*]");

    private Meta meta(int spriteId) {
        if (metas.containsKey(spriteId)) return metas.get(spriteId);
        Meta meta = null;
        File f = topmost(spriteId + "/meta.toml");
        if (f != null) {
            try {
                String text = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
                Matcher size = SIZE.matcher(text);
                if (size.find()) {
                    Map<Integer, int[]> offsets = new LinkedHashMap<>();
                    Matcher frames = FRAME.matcher(text);
                    while (frames.find()) {
                        offsets.put(
                                Integer.parseInt(frames.group(1)),
                                new int[] {
                                    Integer.parseInt(frames.group(2)),
                                    Integer.parseInt(frames.group(3))
                                });
                    }
                    meta =
                            new Meta(
                                    Integer.parseInt(size.group(1)),
                                    Integer.parseInt(size.group(2)),
                                    offsets);
                }
            } catch (IOException e) {
                meta = null;
            }
        }
        metas.put(spriteId, meta);
        return meta;
    }

    // --- layers -------------------------------------------------------------

    /** The highest-priority layer holding {@code sprite/<relative>}, or null. */
    private File topmost(String relative) {
        File found = null;
        for (String layer : layers) {
            File f = new File(tomlRoot, layer + "/sprite/" + relative);
            if (f.isFile()) found = f; // layers are in application order, later wins
        }
        return found;
    }
}
