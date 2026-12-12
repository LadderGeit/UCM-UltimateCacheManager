package com.ucm.test;

import com.ucm.item.CacheItemProvider;
import com.ucm.item.CacheSpriteProvider;
import com.ucm.item.CacheTextureProvider;
import com.ucm.item.ItemCache;
import com.ucm.model.rl.ItemSpriteFactory;
import com.ucm.model.rl.ModelDefinition;
import com.ucm.model.rl.ModelProvider;
import com.ucm.model.rl.RSTextureProvider;
import com.ucm.model.rl.SpriteDefinition;
import com.ucm.model.rl.TextureDefinition;
import com.ucm.model.rl.TextureProvider;

import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import javax.imageio.ImageIO;

/**
 * Headless checks for the texture path.
 *
 * <pre>
 *   java -cp out com.ucm.test.TextureTests [pathToTomlRoot]
 * </pre>
 *
 * <p>The fixtures build a miniature cache in a temp folder, so the reconstruction of a sprite's
 * palette is checked against an image whose exact pixels are known rather than against whatever the
 * real cache happens to contain.
 *
 * <p>Given a real cache it also decodes every texture through the client's own {@code method2680}
 * and compares the result with the source PNG. That is the check worth having: a texture that
 * loads, draws, and shows the wrong pixels looks perfectly plausible on screen, so nothing else
 * would catch it.
 */
public final class TextureTests {

    private static int passed = 0;
    private static final List<String> failures = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        File fixture = buildFixtureCache();
        try {
            parsesTextureTable(fixture);
            reconstructsPaletteExactly(fixture);
            reservesIndexZeroForTransparency(fixture);
            keepsOpaqueBlackVisible(fixture);
            readsFrameOffsets(fixture);
            normalizeExpandsToFullSize(fixture);
            handsOutIndependentPalettes(fixture);
        } finally {
            deleteTree(fixture);
        }

        if (args.length > 0) {
            File root = new File(args[0]);
            everyTextureDecodes(root);
            decodedPixelsMatchTheSource(root);
            noModelReferencesAMissingTexture(root);
            drawsAnIcon(root);
            texturesReachThePixels(root);
            untexturedItemsAreUnaffected(root);
            survivesTemplateCycles(root);
            rasteriserMatchesTheIconAtScaleOne(root);
            largeRenderIsNotAMagnifiedThumbnail(root);
            freeLookTurnsTheItem(root);
            turnsInPlaceRatherThanSliding(root);
            pickingAgreesWithWhatIsDrawn(root);
            animatedTexturesScrollAndStillOnesDoNot(root);
            freeLookKeepsTheTextureOnTheFarSide(root);
            theLitModelIsReusedButNeverStale(root);
        } else {
            System.out.println("  (no cache path given - skipped the real-cache checks)");
        }

        System.out.println();
        System.out.println(passed + " passed, " + failures.size() + " failed");
        for (String f : failures) System.out.println("  FAIL  " + f);
        System.exit(failures.isEmpty() ? 0 : 1);
    }

    // --- fixtures -----------------------------------------------------------

    /** Sprite 9001, four known pixels, wrapped in the smallest cache that works. */
    private static final int[][] FIXTURE_PIXELS = {
        // {argb}
        {0xFF20A0FF}, {0xFF20A0FF},
        {0x00000000}, {0xFF000000},
    };

    private static File buildFixtureCache() throws Exception {
        File root = Files.createTempDirectory("ucm-texture-tests").toFile();
        File sprite = new File(root, "0_jagex/sprite/9001");
        if (!sprite.mkdirs()) throw new IllegalStateException("could not create " + sprite);

        // 2x2 frame that sits at (1, 3) inside a 4x8 sprite.
        BufferedImage img = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
        img.setRGB(0, 0, FIXTURE_PIXELS[0][0]);
        img.setRGB(1, 0, FIXTURE_PIXELS[1][0]);
        img.setRGB(0, 1, FIXTURE_PIXELS[2][0]);
        img.setRGB(1, 1, FIXTURE_PIXELS[3][0]);
        ImageIO.write(img, "png", new File(sprite, "0.png"));

        write(new File(sprite, "meta.toml"), "id = 9001\nsize = [4, 8]\nsprites = [[0, [1, 3]]]\n");

        File texture = new File(root, "0_jagex/texture");
        if (!texture.mkdirs()) throw new IllegalStateException("could not create " + texture);
        write(
                new File(texture, "texture.toml"),
                "7 = { sprites = [9001], animation_direction = 2, animation_speed = 3, "
                        + "idk_0 = 5654, idk_1 = 1, idk_4 = [0] }\n"
                        + "9 = { sprites = [9001], animation_direction = 0, animation_speed = 0, "
                        + "idk_0 = 12, idk_1 = 0, idk_4 = [0] }\n");

        File item = new File(root, "0_jagex/item");
        if (!item.mkdirs()) throw new IllegalStateException("could not create " + item);
        return root;
    }

    private static void write(File f, String text) throws Exception {
        Files.write(f.toPath(), text.getBytes(StandardCharsets.UTF_8));
    }

    private static void deleteTree(File dir) {
        File[] kids = dir.listFiles();
        if (kids != null)
            for (File f : kids) {
                if (f.isDirectory()) deleteTree(f);
                else f.delete();
            }
        dir.delete();
    }

    // --- animation ----------------------------------------------------------

    /**
     * A scrolling texture moves, a still one does not, and neither moves until somebody asks for
     * it.
     *
     * <p>That last part is what keeps the rendering suites honest: SceneTests and MapParityTests
     * compare frames pixel for pixel, and a texture that advanced on its own between two renders
     * would fail them for a reason that has nothing to do with what they check. The clock starts at
     * zero and only a panel that has decided to animate moves it.
     */
    private static void animatedTexturesScrollAndStillOnesDoNot(File root) {
        com.ucm.render.GroundTextures tex = com.ucm.render.GroundTextures.from(root);
        if (tex == null) {
            check("textures load for the animation checks", false);
            return;
        }
        tex.texels(40); // loads one, which is what sets the sheet size

        check("the fire cape's texture animates", tex.animates(40));
        check("the infernal cape's texture animates", tex.animates(59));
        check("a still texture does not", !tex.animates(1));

        tex.setAnimationTime(0);
        check("nothing has scrolled at time zero", tex.offset(40) == 0);

        // Texture 40 is direction 1, speed 2 - two texels per render frame,
        // where a frame is RSTextureProvider.SCROLL_MILLIS. Reading the speed
        // as per game tick instead made it 30 times too slow, slow enough to
        // watch each row land.
        //
        // Timed off the constant rather than the number it currently holds, so
        // the rate stays something anyone can tune without a red suite: it has
        // been changed four times now and these assertions broke on every one
        // of them, which teaches nothing except that the number moved.
        long frame = com.ucm.model.rl.RSTextureProvider.SCROLL_MILLIS;
        tex.setAnimationTime(frame);
        // Negative v, wrapped into the sheet. Every animated texture in this
        // cache is direction 1, and the client's gpu plugin maps that to
        // v = -speed - so the offset counts down from the sheet's height, not
        // up from zero. It was up from zero here, which put a magic tree's
        // stars drifting up the trunk and ran both capes backwards.
        int side = tex.size();
        check(
                "one frame scrolls by the speed, the way the client scrolls it",
                com.ucm.render.GroundTextures.offsetV(tex.offset(40)) == side - 2);
        tex.setAnimationTime(3 * frame);
        check(
                "three frames scroll three times as far",
                com.ucm.render.GroundTextures.offsetV(tex.offset(40)) == side - 6);
        check(
                "direction 1 is -v and 3 is +v, as the client has them",
                com.ucm.model.rl.RSTextureProvider.directionV(1) == -1
                        && com.ucm.model.rl.RSTextureProvider.directionV(3) == 1);
        check(
                "direction 2 is -u and 4 is +u",
                com.ucm.model.rl.RSTextureProvider.directionU(2) == -1
                        && com.ucm.model.rl.RSTextureProvider.directionU(4) == 1);
        check(
                "a direction with no movement offsets nothing",
                com.ucm.model.rl.RSTextureProvider.directionU(1) == 0
                        && com.ucm.model.rl.RSTextureProvider.directionV(2) == 0);
        check(
                "and it scrolls on v, not u",
                com.ucm.render.GroundTextures.offsetU(tex.offset(40)) == 0);

        tex.setAnimationTime(frame * tex.size());
        check(
                "the offset wraps at the sheet's edge rather than running off",
                com.ucm.render.GroundTextures.offsetV(tex.offset(40)) < tex.size());

        tex.setAnimationTime(1200);
        check("a still texture stays put however long it has been", tex.offset(1) == 0);
        tex.setAnimationTime(0);
    }

    // --- texture table ------------------------------------------------------

    /**
     * A turned model keeps its pattern on the faces angled away from the camera.
     *
     * <p>The regression this guards is subtle to describe and obvious to look at. Free look scales
     * the geometry up before projecting it - see {@code Model.renderScale} - to stop the client's
     * fixed-point rotation visibly snapping the silhouette as the item turns. That scaling used to
     * reach the three camera-space points the rasteriser uses as its texture basis. It has no
     * business there: the basis is a ratio, so scaling it cannot change the picture, but it does
     * square into the cross products behind the perspective divide and cost enough precision that
     * the mapping gave up. On the steeply raked lower half of a cape the pattern collapsed into
     * flat horizontal bands that drifted the wrong way as it animated.
     *
     * <p>Measured rather than eyeballed, and measured the way the complaint was made: the stripes
     * run horizontally, so a struck band changes colour far less across a row than an intact one.
     * Comparing the bottom third of the cape against its middle third turns that into a ratio and
     * cancels out the model and the lighting. Both angles below are ones it was reported at. Broken
     * they measure 0.36 and 0.59; whole they measure 0.82 and 0.77.
     *
     * <p>The inventory icon never showed this because it renders at {@code renderScale} 1, which is
     * why the two views disagreed.
     */
    private static void freeLookKeepsTheTextureOnTheFarSide(File root) {
        com.ucm.item.ItemCache cache;
        com.ucm.item.ItemCache.ItemEntry entry;
        try {
            cache = com.ucm.Caches.items(root);
            entry = cache.load(INFERNAL_CAPE);
        } catch (Exception e) {
            check("the infernal cape loads for the free-look check", false);
            return;
        }
        if (entry == null) {
            check("the infernal cape loads for the free-look check", false);
            return;
        }
        com.ucm.item.ItemIcon icons = new com.ucm.item.ItemIcon(cache);
        com.ucm.model.rl.RSTextureProvider.setAnimationTime(0);
        Integer xa = entry.getInt("xan2d"), ya = entry.getInt("yan2d");
        int xan = xa == null ? 0 : xa, yan = ya == null ? 0 : ya;
        // The panel's readout is the item's own angle plus the drag, so the
        // angles it was reported at have to be turned back into drags.
        int[][] shown = {{-31, 34}, {-5, 35}};
        for (int[] at : shown) {
            java.awt.image.BufferedImage img =
                    icons.freeLook(
                            INFERNAL_CAPE,
                            entry,
                            units(at[0]) - yan,
                            units(at[1]) - xan,
                            1.0,
                            0,
                            0,
                            900,
                            700);
            if (img == null) {
                check("the cape renders at yaw " + at[0] + " pitch " + at[1], false);
                continue;
            }
            check(
                    "the pattern survives the lower half at yaw " + at[0] + " pitch " + at[1],
                    bottomToMiddleChurn(img) > 0.70);
        }
    }

    /** Client angles run 0..2048 for a full turn, not 0..360. */
    private static int units(int degrees) {
        return (int) Math.round(degrees / 360.0 * 2048.0);
    }

    /**
     * How much the bottom third of a render changes along its rows, against the middle third. One
     * means the two are equally busy; stripes drive it down.
     */
    private static double bottomToMiddleChurn(java.awt.image.BufferedImage b) {
        int top = b.getHeight(), bottom = -1;
        for (int y = 0; y < b.getHeight(); y++) {
            for (int x = 0; x < b.getWidth(); x++) {
                if ((b.getRGB(x, y) >>> 24) != 0) {
                    if (y < top) top = y;
                    if (y > bottom) bottom = y;
                }
            }
        }
        if (bottom < top) return 0;
        int span = bottom - top + 1;
        double middle = rowChurn(b, top + span / 3, top + 2 * span / 3);
        double lower = rowChurn(b, top + 2 * span / 3, bottom + 1);
        return middle == 0 ? 0 : lower / middle;
    }

    /** Share of side-by-side opaque pixels that differ, over a band of rows. */
    private static double rowChurn(java.awt.image.BufferedImage b, int from, int to) {
        int changed = 0, pairs = 0;
        for (int y = Math.max(0, from); y < to && y < b.getHeight(); y++) {
            for (int x = 1; x < b.getWidth(); x++) {
                int left = b.getRGB(x - 1, y), here = b.getRGB(x, y);
                if ((left >>> 24) == 0 || (here >>> 24) == 0) continue;
                pairs++;
                if (left != here) changed++;
            }
        }
        return pairs == 0 ? 0 : 100.0 * changed / pairs;
    }

    /**
     * The cached lighting follows the angles, and the two views stay apart.
     *
     * <p>Lighting a free-look model is a pass over every vertex and it depends on the angles alone,
     * so panning and zooming used to redo it for a picture that had only moved - about half the
     * cost of a frame. It is cached now, which buys a hazard worth pinning down: the field it
     * caches into is the same one the inventory icon draws from, and the icon uses the game's
     * lighting rather than the view's. Reuse either way round would be silently wrong rather than
     * obviously broken, so both orders are checked here.
     */
    private static void theLitModelIsReusedButNeverStale(File root) {
        com.ucm.item.ItemCache cache;
        com.ucm.item.ItemCache.ItemEntry entry;
        try {
            cache = com.ucm.Caches.items(root);
            entry = cache.load(INFERNAL_CAPE);
        } catch (Exception e) {
            check("the cape loads for the lighting-cache check", false);
            return;
        }
        if (entry == null) {
            check("the cape loads for the lighting-cache check", false);
            return;
        }
        com.ucm.item.ItemIcon icons = new com.ucm.item.ItemIcon(cache);
        com.ucm.model.rl.RSTextureProvider.setAnimationTime(0);
        BufferedImage first = icons.freeLook(INFERNAL_CAPE, entry, 100, 200, 1.0, 0, 0, 400, 400);
        BufferedImage turned = icons.freeLook(INFERNAL_CAPE, entry, 500, 200, 1.0, 0, 0, 400, 400);
        BufferedImage again = icons.freeLook(INFERNAL_CAPE, entry, 100, 200, 1.0, 0, 0, 400, 400);
        check("the same angle renders identically twice", identical(first, again));
        check("a different angle is lit differently", !identical(first, turned));

        BufferedImage icon = icons.large(INFERNAL_CAPE, entry, 4);
        icons.freeLook(INFERNAL_CAPE, entry, 100, 200, 1.0, 0, 0, 400, 400);
        check(
                "the icon keeps the game's lighting after a free look",
                identical(icon, icons.large(INFERNAL_CAPE, entry, 4)));
        check(
                "free look keeps the view's lighting after an icon",
                identical(
                        first,
                        icons.freeLook(INFERNAL_CAPE, entry, 100, 200, 1.0, 0, 0, 400, 400)));
    }

    private static boolean identical(BufferedImage a, BufferedImage b) {
        if (a == null || b == null) return false;
        if (a.getWidth() != b.getWidth() || a.getHeight() != b.getHeight()) return false;
        for (int y = 0; y < a.getHeight(); y++) {
            for (int x = 0; x < a.getWidth(); x++) {
                if (a.getRGB(x, y) != b.getRGB(x, y)) return false;
            }
        }
        return true;
    }

    private static void parsesTextureTable(File root) {
        TextureDefinition[] all = new CacheTextureProvider(new ItemCache(root)).provide();
        check("texture table reads both entries", all.length == 2);

        TextureDefinition seven = byId(all, 7);
        check("texture 7 was found", seven != null);
        if (seven == null) return;

        check(
                "sprites becomes fileIds",
                seven.getFileIds() != null
                        && seven.getFileIds().length == 1
                        && seven.getFileIds()[0] == 9001);
        check("animation_direction is read", seven.animationDirection == 2);
        check("animation_speed is read", seven.animationSpeed == 3);
        check("idk_0 maps to field1777", seven.field1777 == 5654);
        check("idk_1 = 1 means opaque", seven.field1778);
        check("idk_1 = 0 means not opaque", !byId(all, 9).field1778);
        check(
                "idk_4 maps to field1786, one entry per sprite",
                seven.field1786 != null && seven.field1786.length == 1 && seven.field1786[0] == 0);
    }

    private static TextureDefinition byId(TextureDefinition[] all, int id) {
        for (TextureDefinition d : all) if (d.getId() == id) return d;
        return null;
    }

    // --- palette reconstruction ---------------------------------------------

    private static void reconstructsPaletteExactly(File root) {
        SpriteDefinition s = new CacheSpriteProvider(new ItemCache(root)).provide(9001, 0);
        check("sprite 9001 loads", s != null);
        if (s == null) return;

        check("PNG size becomes width/height", s.getWidth() == 2 && s.getHeight() == 2);
        check(
                "meta size becomes maxWidth/maxHeight",
                s.getMaxWidth() == 4 && s.getMaxHeight() == 8);

        // Every visible pixel must come back through the palette bit-identical.
        boolean exact = true;
        for (int i = 0; i < 4; i++) {
            int expected = FIXTURE_PIXELS[i][0];
            if ((expected >>> 24) == 0) continue;
            int rgb = expected & 0xFFFFFF;
            if (rgb == 0) rgb = 1; // black is nudged on purpose
            if (s.palette[s.pixelIdx[i] & 255] != rgb) exact = false;
        }
        check("palette round-trips every visible pixel exactly", exact);

        check(
                "repeated colours share one palette entry",
                s.pixelIdx[0] == s.pixelIdx[1] && s.palette.length == 3);
    }

    private static void reservesIndexZeroForTransparency(File root) {
        SpriteDefinition s = new CacheSpriteProvider(new ItemCache(root)).provide(9001, 0);
        check("transparent pixel indexes 0", s.pixelIdx[2] == 0);
        check("palette entry 0 is transparent", s.palette[0] == 0);
    }

    private static void keepsOpaqueBlackVisible(File root) {
        SpriteDefinition s = new CacheSpriteProvider(new ItemCache(root)).provide(9001, 0);
        // Reading as 0 would punch a hole where the model should be solid black.
        check("opaque black does not index 0", s.pixelIdx[3] != 0);
        check("opaque black is stored as 0x000001", s.palette[s.pixelIdx[3] & 255] == 1);
    }

    private static void readsFrameOffsets(File root) {
        SpriteDefinition s = new CacheSpriteProvider(new ItemCache(root)).provide(9001, 0);
        check("frame offset comes from meta.toml", s.getOffsetX() == 1 && s.getOffsetY() == 3);
    }

    private static void normalizeExpandsToFullSize(File root) {
        SpriteDefinition s = new CacheSpriteProvider(new ItemCache(root)).provide(9001, 0);
        int wasAt = s.pixelIdx[0];
        s.normalize();

        check(
                "normalize grows the buffer to the full sprite",
                s.pixelIdx.length == 4 * 8 && s.getWidth() == 4 && s.getHeight() == 8);
        check("normalize moves the frame to its offset", (s.pixelIdx[1 + 3 * 4] & 255) == wasAt);
        check(
                "normalize leaves the padding transparent",
                s.pixelIdx[0] == 0 && s.pixelIdx[4 * 8 - 1] == 0);
    }

    private static void handsOutIndependentPalettes(File root) {
        CacheSpriteProvider provider = new CacheSpriteProvider(new ItemCache(root));
        SpriteDefinition first = provider.provide(9001, 0);
        first.palette[1] = 0x123456; // the decoder mutates this in place
        SpriteDefinition second = provider.provide(9001, 0);
        check("a second call is not affected by the first", second.palette[1] != 0x123456);
    }

    // --- against a real cache -----------------------------------------------

    private static void everyTextureDecodes(File root) {
        ItemCache cache = new ItemCache(root);
        CacheTextureProvider textures = new CacheTextureProvider(cache);
        CacheSpriteProvider sprites = new CacheSpriteProvider(cache);
        RSTextureProvider rs = new RSTextureProvider(textures, sprites);

        int decoded = 0, expected = textures.provide().length;
        List<String> broken = new ArrayList<>();
        for (TextureDefinition def : textures.provide()) {
            try {
                int[] pixels = rs.load(def.getId());
                if (pixels != null && pixels.length == 128 * 128) decoded++;
                else
                    broken.add(
                            "texture "
                                    + def.getId()
                                    + " gave "
                                    + (pixels == null ? "null" : pixels.length + " pixels"));
            } catch (RuntimeException e) {
                broken.add("texture " + def.getId() + ": " + e);
            }
        }
        check(
                "all "
                        + expected
                        + " textures decode to 128x128 ("
                        + decoded
                        + " did)"
                        + (broken.isEmpty() ? "" : " - " + broken.get(0)),
                decoded == expected);
    }

    /**
     * The decoded texture must be the source PNG with the brightness curve applied - nothing
     * shifted, nothing rearranged.
     */
    private static void decodedPixelsMatchTheSource(File root) throws Exception {
        ItemCache cache = new ItemCache(root);
        CacheTextureProvider textures = new CacheTextureProvider(cache);
        CacheSpriteProvider sprites = new CacheSpriteProvider(cache);
        RSTextureProvider rs = new RSTextureProvider(textures, sprites);

        int checked = 0, mismatched = 0;
        String firstBad = null;

        for (TextureDefinition def : textures.provide()) {
            int spriteId = def.getFileIds()[0];
            File png = findSprite(cache, spriteId);
            if (png == null) continue;
            BufferedImage img = ImageIO.read(png);
            SpriteDefinition meta = sprites.provide(spriteId, 0);
            if (meta == null || meta.getMaxWidth() != 128) continue; // the 64s are upscaled

            int[] pixels = rs.load(def.getId());
            if (pixels == null) continue;

            int ox = meta.getOffsetX(), oy = meta.getOffsetY();
            for (int y = 0; y < img.getHeight(); y++) {
                for (int x = 0; x < img.getWidth(); x++) {
                    int argb = img.getRGB(x, y);
                    if ((argb >>> 24) == 0) continue;
                    int rgb = argb & 0xFFFFFF;
                    if (rgb == 0) rgb = 1;
                    int want = TextureDefinition.adjustRGB(rgb, 0.8D);
                    int got = pixels[(y + oy) * 128 + (x + ox)];
                    if (want != got) {
                        mismatched++;
                        if (firstBad == null) {
                            firstBad =
                                    String.format(
                                            "texture %d at (%d,%d): wanted %06X, got %06X",
                                            def.getId(), x, y, want, got);
                        }
                    }
                }
            }
            checked++;
        }
        check(
                "decoded pixels match the source across "
                        + checked
                        + " full-size textures"
                        + (firstBad == null
                                ? ""
                                : " - " + mismatched + " wrong, first " + firstBad),
                mismatched == 0 && checked > 0);
    }

    private static File findSprite(ItemCache cache, int spriteId) {
        File found = null;
        for (String layer : cache.layers()) {
            File f = new File(cache.tomlRoot(), layer + "/sprite/" + spriteId + "/0.png");
            if (f.isFile()) found = f;
        }
        return found;
    }

    /**
     * The client indexes its texture table directly, so a model naming a texture the table does not
     * have is an array bounds error mid-render rather than a missing texture. Worth knowing before
     * it happens.
     */
    private static void noModelReferencesAMissingTexture(File root) throws Exception {
        ItemCache cache = new ItemCache(root);
        Set<Integer> known = new HashSet<>();
        int max = -1;
        for (TextureDefinition d : new CacheTextureProvider(cache).provide()) {
            known.add(d.getId());
            max = Math.max(max, d.getId());
        }

        Set<Integer> dangling = new HashSet<>();
        Set<Integer> outOfRange = new HashSet<>();
        for (Integer id : cache.itemIds()) {
            Integer modelId = cache.load(id).getInt("inventory_model");
            if (modelId == null) continue;
            ModelDefinition m = cache.model(modelId);
            if (m == null || m.faceTextures == null) continue;
            for (short t : m.faceTextures) {
                if (t == -1) continue;
                if (t > max) outOfRange.add((int) t);
                else if (!known.contains((int) t)) dangling.add((int) t);
            }
        }
        check(
                "no model names a texture past the end of the table " + outOfRange,
                outOfRange.isEmpty());
        check("no model names a gap in the table " + dangling, dangling.isEmpty());
    }

    // --- the icons themselves -----------------------------------------------

    /** Infernal cape: 30 of its 433 faces carry a texture, per {@link TextureAudit}. */
    private static final int INFERNAL_CAPE = 21295;

    private static void drawsAnIcon(File root) {
        BufferedImage icon = new com.ucm.item.ItemIcon(new ItemCache(root)).icon(INFERNAL_CAPE);
        check(
                "the infernal cape renders to a 36x32 icon",
                icon != null && icon.getWidth() == 36 && icon.getHeight() == 32);
    }

    /**
     * Proves the textures are sampled rather than merely loaded.
     *
     * <p>Counting "textured-looking" pixels would not prove anything - a lava cape is going to be
     * orange either way, and a texture lookup that silently returned the face's flat colour would
     * pass. So the item is drawn twice, the second time with every texture replaced by flat
     * magenta. If the rasteriser is really reading texels, the two images differ; if the texture
     * path is dead, they are identical no matter what is in the table.
     */
    private static void texturesReachThePixels(File root) throws Exception {
        ItemCache cache = new ItemCache(root);
        int differing = renderDifference(cache, INFERNAL_CAPE);
        check(
                "replacing the textures changes the infernal cape ("
                        + differing
                        + " pixels differ)",
                differing > 0);
    }

    /**
     * The control. Without it the check above could pass for the wrong reason - any instability in
     * the renderer would show up as a difference too.
     */
    private static void untexturedItemsAreUnaffected(File root) throws Exception {
        ItemCache cache = new ItemCache(root);
        Integer plain = firstUntexturedItem(cache);
        if (plain == null) {
            check("found an untextured item to use as a control", false);
            return;
        }
        int differing = renderDifference(cache, plain);
        check(
                "replacing the textures leaves untextured item "
                        + plain
                        + " identical ("
                        + differing
                        + " pixels differ)",
                differing == 0);
    }

    /**
     * Every item must render in bounded time, including the ones whose placeholder chain loops -
     * see the note in {@code CacheItemProvider}.
     *
     * <p>This one is a real regression test: before the guard, item 30004 sent the factory into
     * unbounded recursion that exhausted the heap rather than the stack, so it did not throw
     * somewhere catchable - it killed the editor.
     */
    private static void survivesTemplateCycles(File root) {
        com.ucm.item.ItemIcon icons = new com.ucm.item.ItemIcon(new ItemCache(root));
        long started = System.currentTimeMillis();
        BufferedImage icon = icons.icon(30004);
        long took = System.currentTimeMillis() - started;

        check(
                "an item whose placeholder chain loops still renders (" + took + "ms)",
                icon != null && took < 5000);
    }

    // --- the free-camera rasteriser -----------------------------------------

    /**
     * The load-bearing check for {@code ModelRasteriser}.
     *
     * <p>Its whole claim is that it is the client's render with a different camera. At scale 1 the
     * camera is the client's too, so the two must agree exactly - and if they do, the magnified
     * view is provably the same picture rather than a second renderer that happens to look similar.
     *
     * <p>Checked across a spread of items, textured and not, skipping any that composite an overlay
     * the rasteriser deliberately leaves out.
     */
    private static void rasteriserMatchesTheIconAtScaleOne(File root) throws Exception {
        ItemCache cache = new ItemCache(root);
        com.ucm.item.ItemIcon icons = new com.ucm.item.ItemIcon(cache);

        int compared = 0, identical = 0;
        String firstBad = null;

        for (Integer id : cache.itemIds()) {
            if (compared >= 400) break;
            ItemCache.ItemEntry entry = cache.load(id);
            if (entry.getInt("inventory_model") == null) continue;
            // The factory draws a scroll or a ghost over these; see the class note.
            if (entry.getInt("noted_template") != null) continue;
            if (entry.getInt("placeholder_template_id") != null) continue;
            if (entry.getInt("bought_template_id") != null) continue;

            // Undecorated, because the icon draws a border and a drop shadow
            // over the finished sprite and the magnified view does not. What is
            // being checked here is that the two renders agree, not that they
            // decorate the result the same way.
            BufferedImage viaFactory = icons.undecorated(id, entry, 1);
            BufferedImage viaRasteriser = icons.large(id, entry, 1);
            if (viaFactory == null || viaRasteriser == null) continue;
            compared++;

            int differing = 0;
            for (int y = 0; y < 32; y++) {
                for (int x = 0; x < 36; x++) {
                    if (viaFactory.getRGB(x, y) != viaRasteriser.getRGB(x, y)) differing++;
                }
            }
            if (differing == 0) identical++;
            else if (firstBad == null) {
                firstBad = "item " + id + " differs in " + differing + " of 1152 pixels";
            }
        }

        check(
                "the rasteriser reproduces the icon exactly at scale 1 ("
                        + identical
                        + " of "
                        + compared
                        + ")"
                        + (firstBad == null ? "" : " - " + firstBad),
                compared > 0 && identical == compared);
    }

    /**
     * A blown-up thumbnail has no more detail than the thumbnail. This one should, which is the
     * difference the magnified panel exists to show.
     */
    private static void largeRenderIsNotAMagnifiedThumbnail(File root) throws Exception {
        ItemCache cache = new ItemCache(root);
        com.ucm.item.ItemIcon icons = new com.ucm.item.ItemIcon(cache);
        ItemCache.ItemEntry entry = cache.load(INFERNAL_CAPE);

        BufferedImage large = icons.large(INFERNAL_CAPE, entry, 6);
        check(
                "the magnified render is drawn at full size",
                large != null && large.getWidth() == 36 * 6 && large.getHeight() == 32 * 6);
        if (large == null) return;

        // Upscaling 36x32 by 6 can only produce colours the small one already
        // had. More distinct colours therefore means genuinely more detail.
        BufferedImage small = icons.iconFor(INFERNAL_CAPE, entry, 1);
        check(
                "the magnified render carries detail the icon cannot",
                colours(large) > colours(small));
    }

    private static int colours(BufferedImage img) {
        Set<Integer> seen = new HashSet<>();
        for (int y = 0; y < img.getHeight(); y++) {
            for (int x = 0; x < img.getWidth(); x++) seen.add(img.getRGB(x, y));
        }
        return seen.size();
    }

    private static void freeLookTurnsTheItem(File root) throws Exception {
        ItemCache cache = new ItemCache(root);
        com.ucm.item.ItemIcon icons = new com.ucm.item.ItemIcon(cache);
        ItemCache.ItemEntry entry = cache.load(INFERNAL_CAPE);

        BufferedImage front = icons.freeLook(INFERNAL_CAPE, entry, 0, 0, 1.0, 0, 0, 300, 300);
        BufferedImage turned = icons.freeLook(INFERNAL_CAPE, entry, 512, 0, 1.0, 0, 0, 300, 300);
        check(
                "free look renders at the panel size",
                front != null && front.getWidth() == 300 && front.getHeight() == 300);
        if (front == null || turned == null) return;

        int differing = 0, drawn = 0;
        for (int y = 0; y < 300; y++) {
            for (int x = 0; x < 300; x++) {
                if (front.getRGB(x, y) != turned.getRGB(x, y)) differing++;
                if ((front.getRGB(x, y) >>> 24) != 0) drawn++;
            }
        }
        check("free look actually draws the item (" + drawn + " pixels)", drawn > 500);
        check("a quarter turn changes the picture (" + differing + " pixels)", differing > 500);
    }

    /**
     * Dragging must turn the item, not sling it around the panel.
     *
     * <p>Rotation happens about the model's origin, and the client places a model by assuming its
     * geometry hangs from y = 0. Item models that sit off their own origin - the cannon stand is a
     * piece of a larger assembly - break that assumption, and the gap between the assumed centre
     * and the real one acts as a radius once the camera pitches. Item 8 used to travel 106 pixels
     * vertically across a tilt, which reads as the item sliding rather than turning.
     *
     * <p>Measured on the drawn pixels rather than on the maths, so it is testing what the user
     * sees. The threshold is loose on purpose: an asymmetric silhouette genuinely moves its own
     * centroid as it turns even about a perfect pivot, so this is set to catch a swing, not to
     * demand stillness.
     */
    private static void turnsInPlaceRatherThanSliding(File root) throws Exception {
        ItemCache cache = new ItemCache(root);
        com.ucm.item.ItemIcon icons = new com.ucm.item.ItemIcon(cache);

        // 8 is the known-bad case; the rest are a spread of ordinary items so a
        // fix that only special-cased item 8 would not pass.
        int[] ids = {8, 6, 10, 995, 1038, 4151, 11832, INFERNAL_CAPE};
        int worst = 0, worstId = -1;
        for (int id : ids) {
            ItemCache.ItemEntry entry;
            try {
                entry = cache.load(id);
            } catch (Exception e) {
                continue; // a cache without this item is not this test's problem
            }
            int drift = verticalDrift(icons, id, entry);
            if (drift > worst) {
                worst = drift;
                worstId = id;
            }
        }
        check(
                "the model turns in place under a pitch drag (worst "
                        + worst
                        + "px on item "
                        + worstId
                        + ")",
                worstId != -1 && worst <= 30);
    }

    /** Peak-to-peak vertical travel of the drawn pixels across a pitch sweep. */
    private static int verticalDrift(com.ucm.item.ItemIcon icons, int id, ItemCache.ItemEntry entry)
            throws Exception {
        int min = Integer.MAX_VALUE, max = Integer.MIN_VALUE;
        for (int pitch = 0; pitch <= 400; pitch += 50) {
            BufferedImage img = icons.freeLook(id, entry, 0, pitch, 1.0, 0, 0, 240, 220);
            if (img == null) return 0;
            long n = 0, sy = 0;
            for (int y = 0; y < 220; y++) {
                for (int x = 0; x < 240; x++) {
                    if ((img.getRGB(x, y) >>> 24) == 0) continue;
                    n++;
                    sy += y;
                }
            }
            if (n == 0) continue;
            int centre = (int) (sy / n);
            min = Math.min(min, centre);
            max = Math.max(max, centre);
        }
        return max < 0 ? 0 : max - min;
    }

    /**
     * Ctrl+click must land on the face you can see.
     *
     * <p>Picking reads the projection the rasteriser left behind rather than recomputing it, so the
     * two should agree pixel for pixel: every drawn pixel belongs to some face, and every
     * transparent one to none. They can still disagree along a shared triangle edge, where the two
     * use different tie-breaking, so this asks for near-perfect rather than perfect and prints what
     * it actually got.
     */
    private static void pickingAgreesWithWhatIsDrawn(File root) throws Exception {
        ItemCache cache = new ItemCache(root);
        com.ucm.item.ItemIcon icons = new com.ucm.item.ItemIcon(cache);
        ItemCache.ItemEntry entry = cache.load(INFERNAL_CAPE);
        ModelDefinition model = cache.model(entry.getInt("inventory_model"));

        int size = 300;
        BufferedImage shot = icons.freeLook(INFERNAL_CAPE, entry, 0, 0, 1.0, 0, 0, size, size);
        if (shot == null) {
            check("free look rendered for the picking check", false);
            return;
        }

        int agree = 0, total = 0, outOfRange = 0;
        for (int y = 0; y < size; y += 3) {
            for (int x = 0; x < size; x += 3) {
                boolean drawn = (shot.getRGB(x, y) >>> 24) != 0;
                int face = icons.faceAt(x, y);
                if (face >= model.faceCount) outOfRange++;
                total++;
                if (drawn == (face >= 0)) agree++;
            }
        }
        double rate = 100.0 * agree / Math.max(1, total);
        check(
                String.format(
                        "picking matches the drawn pixels (%.1f%% of %d sampled)", rate, total),
                rate > 97.0);
        check("no pick resolves to a face the model does not have", outOfRange == 0);
        check("the background picks nothing", icons.faceAt(2, 2) < 0);
    }

    /** How many pixels change when every texture is swapped for flat magenta. */
    private static int renderDifference(ItemCache cache, int itemId) throws Exception {
        CacheItemProvider items = new CacheItemProvider(cache);
        CacheSpriteProvider sprites = new CacheSpriteProvider(cache);
        ModelProvider models = cache::freshModel;

        BufferedImage real =
                ItemSpriteFactory.createSprite(
                        items,
                        models,
                        sprites,
                        new CacheTextureProvider(cache),
                        itemId,
                        1,
                        0,
                        0,
                        false);
        BufferedImage flat =
                ItemSpriteFactory.createSprite(
                        items,
                        models,
                        sprites,
                        flattenedTextures(cache, 0xFF00FF),
                        itemId,
                        1,
                        0,
                        0,
                        false);
        if (real == null || flat == null) return -1;

        int differing = 0;
        for (int y = 0; y < real.getHeight(); y++) {
            for (int x = 0; x < real.getWidth(); x++) {
                if (real.getRGB(x, y) != flat.getRGB(x, y)) differing++;
            }
        }
        return differing;
    }

    /**
     * The real texture table with every texture's pixels pre-filled to one colour. {@code
     * RSTextureProvider} hands back a definition's pixels untouched when they are already set, so
     * this replaces the image without disturbing anything else about the texture.
     */
    private static TextureProvider flattenedTextures(ItemCache cache, int rgb) {
        TextureDefinition[] all = new CacheTextureProvider(cache).provide();
        for (TextureDefinition def : all) {
            int[] pixels = new int[128 * 128];
            java.util.Arrays.fill(pixels, rgb);
            def.pixels = pixels;
        }
        return () -> all;
    }

    private static Integer firstUntexturedItem(ItemCache cache) throws Exception {
        for (Integer id : cache.itemIds()) {
            Integer modelId = cache.load(id).getInt("inventory_model");
            if (modelId == null) continue;
            ModelDefinition m = cache.model(modelId);
            if (m == null || m.faceCount == 0) continue;
            if (m.faceTextures != null) continue;
            return id;
        }
        return null;
    }

    // --- harness ------------------------------------------------------------

    private static void check(String what, boolean ok) {
        if (ok) {
            passed++;
            System.out.println("  ok    " + what);
        } else failures.add(what);
    }
}
