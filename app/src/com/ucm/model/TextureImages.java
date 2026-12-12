package com.ucm.model;

import com.ucm.item.CacheSpriteProvider;
import com.ucm.item.CacheTextureProvider;
import com.ucm.item.ItemCache;
import com.ucm.model.rl.RSTextureProvider;

import java.awt.image.BufferedImage;
import java.io.File;
import java.util.List;

import javax.imageio.ImageIO;

/**
 * Writes cache textures out as PNGs, so an exported model can be looked at with its textures on in
 * Blender.
 *
 * <p>RuneScape keeps textures as sprites inside the cache, not as image files, so an OBJ has
 * nothing to point {@code map_Kd} at. Without one Blender shows flat grey and the only way to see
 * whether a texture landed correctly is to build the cache and walk to the object in game.
 *
 * <p>The images are decoded through the same provider the renderer uses, so what Blender shows is
 * what the client would sample.
 */
public final class TextureImages {

    private TextureImages() {}

    /** What was written, for the export dialog to report. */
    public static final class Result {
        public final int written;
        public final int missing;

        Result(int written, int missing) {
            this.written = written;
            this.missing = missing;
        }
    }

    /**
     * Writes one PNG per texture into {@code folder}, named as {@link ObjExport#imageName}.
     *
     * @param cache the toml root, for decoding the sprites
     */
    public static Result write(File cache, List<Integer> textureIds, File folder) {
        if (textureIds == null || textureIds.isEmpty()) {
            return new Result(0, 0);
        }

        RSTextureProvider provider;
        try {
            ItemCache items = com.ucm.Caches.items(cache);
            provider =
                    new RSTextureProvider(
                            new CacheTextureProvider(items), new CacheSpriteProvider(items));
        } catch (Exception | StackOverflowError ex) {
            return new Result(0, textureIds.size());
        }

        int written = 0, missing = 0;
        for (int id : textureIds) {
            BufferedImage image = decode(provider, id);
            if (image == null) {
                missing++;
                continue;
            }
            try {
                ImageIO.write(image, "png", new File(folder, ObjExport.imageName(id)));
                written++;
            } catch (Exception ex) {
                missing++;
            }
        }
        return new Result(written, missing);
    }

    /**
     * One texture as an image, flipped top to bottom.
     *
     * <p>The flip is the difference between the two conventions: the client indexes its texture by
     * row from the top, and OBJ measures v from the bottom. Flipping the image rather than the
     * coordinates keeps the {@code vt} values in the file exactly as RuneScape means them, so the
     * importer can solve them back without having to undo anything.
     */
    public static BufferedImage decode(RSTextureProvider provider, int id) {
        int[] pixels;
        try {
            pixels = provider.load(id);
        } catch (Exception | StackOverflowError ex) {
            return null;
        }
        if (pixels == null || pixels.length == 0) {
            return null;
        }
        int size = (int) Math.round(Math.sqrt(pixels.length));
        if (size * size != pixels.length) {
            return null;
        }

        BufferedImage image = new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < size; y++) {
            int row = (size - 1 - y) * size;
            for (int x = 0; x < size; x++) {
                image.setRGB(x, y, pixels[row + x]);
            }
        }
        return image;
    }
}
