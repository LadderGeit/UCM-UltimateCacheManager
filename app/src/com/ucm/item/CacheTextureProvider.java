package com.ucm.item;

import com.ucm.model.rl.TextureDefinition;
import com.ucm.model.rl.TextureProvider;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The cache's texture table, in the shape {@code ItemSpriteFactory} expects.
 *
 * <p>Unlike items and models, textures live in a single file per layer - {@code
 * texture/texture.toml} - holding one inline table per id:
 *
 * <pre>
 * 0 = { sprites = [447], animation_direction = 0, animation_speed = 0,
 *       idk_0 = 5654, idk_1 = 1, idk_4 = [0] }
 * </pre>
 *
 * <p>Layers are applied in the same order as everywhere else, an id at a time, so a patch layer
 * redefining texture 12 leaves the other 129 alone.
 *
 * <h2>Those {@code idk_} keys</h2>
 *
 * The dumper did not know what three of these fields were for, so it numbered them by position.
 * Read against the order the client decodes a texture in, they line up as {@code field1777,
 * field1778, field1780, field1781, field1786} - but position alone is weak evidence, so the two
 * that appear in this cache were checked against the sprites themselves:
 *
 * <ul>
 *   <li>{@code idk_1} is the "fully opaque" flag. Predicted opacity from it and compared against
 *       the actual alpha of every one of this cache's 129 texture sprites: 129 agree, 0 disagree.
 *       The rasteriser reads this to choose between its opaque and its transparency-checking inner
 *       loop, so getting it wrong would show.
 *   <li>{@code idk_0} <em>is</em> the average colour, despite an earlier note here saying it was
 *       not. That note compared it against the sprites' real averages as rgb and found no
 *       relationship, which is right and beside the point: it holds a packed 6/3/7 <b>hsl</b>, the
 *       same shape a colour palette is indexed by, and the client's accessor for it is misnamed
 *       {@code getAverageTextureRGB}. Read that way the values are obviously right - lava averages
 *       to orange, water to blue, gravel to grey - and {@code FloorColours} now paints texture-only
 *       overlays from it rather than falling through to the underlay.
 *   <li>{@code idk_2} and {@code idk_3} only exist for multi-sprite textures, and this cache has
 *       none - every texture names exactly one sprite. They are parsed anyway rather than left to
 *       surprise someone later.
 * </ul>
 */
public final class CacheTextureProvider implements TextureProvider {

    private final File tomlRoot;
    private final List<String> layers;
    private TextureDefinition[] cached;

    public CacheTextureProvider(ItemCache cache) {
        this.tomlRoot = cache.tomlRoot();
        this.layers = cache.layers();
    }

    /**
     * Every texture, id order.
     *
     * <p>The same instances come back on every call, deliberately: {@code RSTextureProvider} caches
     * a texture's decoded pixels on the definition itself, and that cache is only worth anything if
     * the definition survives.
     */
    @Override
    public TextureDefinition[] provide() {
        if (cached == null) cached = read();
        return cached;
    }

    private TextureDefinition[] read() {
        Map<Integer, TextureDefinition> byId = new LinkedHashMap<>();
        for (String layer : layers) {
            File f = new File(tomlRoot, layer + "/texture/texture.toml");
            if (!f.isFile()) continue;
            String text;
            try {
                text = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            } catch (IOException e) {
                continue; // an unreadable layer should not blank the textures
            }
            for (String line : text.split("\n")) {
                TextureDefinition def = parse(line);
                if (def != null) byId.put(def.getId(), def);
            }
        }
        Collection<TextureDefinition> all = byId.values();
        return all.toArray(new TextureDefinition[0]);
    }

    // --- parsing ------------------------------------------------------------

    private static final Pattern ENTRY = Pattern.compile("^\\s*(\\d+)\\s*=\\s*\\{(.*)}\\s*$");

    /** One {@code id = { ... }} line, or null when the line is not one. */
    private static TextureDefinition parse(String line) {
        Matcher m = ENTRY.matcher(line);
        if (!m.matches()) return null;

        String body = m.group(2);
        int[] sprites = ints(body, "sprites");
        if (sprites == null || sprites.length == 0) return null; // nothing to draw

        TextureDefinition def = new TextureDefinition();
        def.setId(Integer.parseInt(m.group(1)));
        def.setFileIds(sprites);
        def.animationDirection = scalar(body, "animation_direction", 0);
        def.animationSpeed = scalar(body, "animation_speed", 0);
        def.field1777 = scalar(body, "idk_0", 0);
        def.field1778 = scalar(body, "idk_1", 0) != 0;
        def.field1780 = ints(body, "idk_2");
        def.field1781 = ints(body, "idk_3");

        int[] colourOps = ints(body, "idk_4");
        // One entry per sprite, and the decode loop indexes it unconditionally -
        // a short array would be an out-of-bounds rather than a missing tint.
        if (colourOps == null || colourOps.length < sprites.length) {
            int[] padded = new int[sprites.length];
            if (colourOps != null) System.arraycopy(colourOps, 0, padded, 0, colourOps.length);
            colourOps = padded;
        }
        def.field1786 = colourOps;
        return def;
    }

    private static int scalar(String body, String key, int fallback) {
        Matcher m = Pattern.compile("(?<![\\w])" + key + "\\s*=\\s*(-?\\d+)").matcher(body);
        return m.find() ? Integer.parseInt(m.group(1)) : fallback;
    }

    private static int[] ints(String body, String key) {
        Matcher m = Pattern.compile("(?<![\\w])" + key + "\\s*=\\s*\\[([^]]*)]").matcher(body);
        if (!m.find()) return null;
        List<Integer> out = new ArrayList<>();
        Matcher n = Pattern.compile("-?\\d+").matcher(m.group(1));
        while (n.find()) out.add(Integer.parseInt(n.group()));
        int[] arr = new int[out.size()];
        for (int i = 0; i < arr.length; i++) arr[i] = out.get(i);
        return arr;
    }
}
