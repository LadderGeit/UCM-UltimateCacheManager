package com.ucm.render;

import com.ucm.item.CacheSpriteProvider;
import com.ucm.item.CacheTextureProvider;
import com.ucm.item.ItemCache;
import com.ucm.model.rl.RSTextureProvider;

import java.io.File;
import java.util.HashMap;
import java.util.Map;

/**
 * Decoded ground textures, by id, loaded once each.
 *
 * <p>Thin on purpose: the decoding is all in the vendored {@link RSTextureProvider}, which {@code
 * TextureTests} already checks against the sprites themselves. What this adds is the two things a
 * caller would otherwise have to remember.
 *
 * <p>The first is that the provider hands back its rows <b>bottom-up</b> - {@code
 * TextureImages.decode} flips them on the way to a {@code BufferedImage}. Sampling that array
 * directly gives every ground texture upside down, which on a tiling texture is close to invisible
 * and wrong everywhere. They are flipped once here instead.
 *
 * <p>The second is that a miss must be remembered. A texture that fails to decode would otherwise
 * be retried for every tile that uses it, every frame.
 */
public final class GroundTextures {

    /** A texture's scroll offset packs u above v, each in this many bits. */
    private static final int OFFSET_BITS = Short.SIZE, OFFSET_MASK = (1 << OFFSET_BITS) - 1;

    private final RSTextureProvider provider;
    private final Map<Integer, int[]> loaded = new HashMap<>();
    private int size = -1;

    private GroundTextures(RSTextureProvider provider) {
        this.provider = provider;
    }

    /** Null when the cache has no usable texture table, rather than throwing. */
    public static GroundTextures from(File cacheRoot) {
        if (cacheRoot == null || !cacheRoot.isDirectory()) {
            return null;
        }
        try {
            ItemCache items = com.ucm.Caches.items(cacheRoot);
            return new GroundTextures(
                    new RSTextureProvider(
                            new CacheTextureProvider(items), new CacheSpriteProvider(items)));
        } catch (Exception | StackOverflowError ex) {
            return null;
        }
    }

    /** Row-major, top-down, {@link #size()} squared. Null when unavailable. */
    public int[] texels(int id) {
        if (id < 0) {
            return null;
        }
        if (loaded.containsKey(id)) {
            return loaded.get(id);
        }
        int[] pixels = null;
        try {
            // The base sheet, never the scrolled one: this path animates by
            // offsetting the sample instead, and taking both would move twice.
            pixels = provider.loadBase(id);
        } catch (Exception | StackOverflowError ex) {
            pixels = null;
        }
        int[] out = null;
        if (pixels != null && pixels.length > 0) {
            int side = (int) Math.round(Math.sqrt(pixels.length));
            if (side * side == pixels.length) {
                out = new int[pixels.length];
                for (int y = 0; y < side; y++) {
                    System.arraycopy(pixels, (side - 1 - y) * side, out, y * side, side);
                }
                size = side;
            }
        }
        loaded.put(id, out);
        return out;
    }

    /** Side length of a texture, once one has been loaded; -1 before that. */
    public int size() {
        return size;
    }

    // --- animation -------------------------------------------------------

    /**
     * How far the animated textures have scrolled, in milliseconds.
     *
     * <p>Zero unless a caller sets it, which is what keeps every existing render deterministic: the
     * map parity and scene suites compare rendered frames, and a texture that moved on its own
     * between two of them would fail them for the wrong reason. Only a panel that has decided to
     * animate advances this.
     */
    private long animationMillis;

    public void setAnimationTime(long millis) {
        this.animationMillis = millis;
        // The icon renderer builds its own provider per call, so its clock is
        // shared and static. One setter keeps the two paths in step.
        com.ucm.model.rl.RSTextureProvider.setAnimationTime(millis);
    }

    /** Whether a texture scrolls at all - 22 of them in this cache do. */
    public boolean animates(int id) {
        com.ucm.model.rl.TextureDefinition def = provider.definition(id);
        return def != null && def.animationSpeed != 0 && def.animationDirection != 0;
    }

    /**
     * The texel offset to sample an animated texture at, packed as {@code du << 16 | dv & 0xFFFF},
     * or zero for a texture that does not move.
     *
     * <p>The client scrolls the sheet itself; sampling at an offset is the same picture without
     * copying the pixels every frame. Speed is in texels per render frame, which is 20ms - not per
     * game tick.
     *
     * <p>Only direction 1 is implemented, because it is the only one this cache uses - all 22
     * animated textures, the fire cape's 40 and the infernal cape's 59 among them, are direction 1.
     * Anything else scrolls not at all rather than scrolling wrongly.
     */
    public int offset(int id) {
        com.ucm.model.rl.TextureDefinition def = provider.definition(id);
        if (def == null || def.animationSpeed == 0 || size <= 0) {
            return 0;
        }
        // The rate comes from RSTextureProvider rather than being repeated
        // here, so the map view and the icons cannot drift apart.
        int texels =
                (int)
                        (animationMillis
                                * def.animationSpeed
                                / com.ucm.model.rl.RSTextureProvider.SCROLL_MILLIS);
        // The client's directions, not a guess: 1 is -v, 3 is +v, 2 is -u and
        // 4 is +u. This path adds the offset to the sampled coordinate, which is
        // the same sign the client's own table is written in.
        int du = com.ucm.model.rl.RSTextureProvider.directionU(def.animationDirection) * texels;
        int dv = com.ucm.model.rl.RSTextureProvider.directionV(def.animationDirection) * texels;
        int shiftU = ((du % size) + size) % size;
        int shiftV = ((dv % size) + size) % size;
        return (shiftU << OFFSET_BITS) | (shiftV & OFFSET_MASK);
    }

    /**
     * How a texture scrolls, for drawing somewhere else: {@code {speed, directionU, directionV}},
     * or null for one that does not move. The same numbers {@link #offset} works from, so the two
     * cannot disagree.
     */
    public int[] scroll(int id) {
        com.ucm.model.rl.TextureDefinition def = provider.definition(id);
        if (def == null || def.animationSpeed == 0) {
            return null;
        }
        return new int[] {
            def.animationSpeed,
            com.ucm.model.rl.RSTextureProvider.directionU(def.animationDirection),
            com.ucm.model.rl.RSTextureProvider.directionV(def.animationDirection)
        };
    }

    public static int offsetU(int packed) {
        return packed >>> OFFSET_BITS;
    }

    public static int offsetV(int packed) {
        return packed & OFFSET_MASK;
    }
}
