package com.ucm.render.gl;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * Every texture a capture has met, numbered as layers of one texture array.
 *
 * <p>Keyed by the texel array itself rather than a texture id: that is what the raster is handed,
 * and {@code GroundTextures} gives out the same array for the same texture every time, so identity
 * is exactly "the same texture".
 *
 * <p>Filled while capturing, on any thread; uploaded by the renderer, which asks what it has not
 * sent yet.
 */
final class Textures {

    private final Map<int[], Integer> layers = new IdentityHashMap<>();
    private final List<int[]> order = new ArrayList<>();
    private int size = -1;

    /** The layer for a texture, numbering it if it is new. */
    synchronized int layerOf(int[] texels, int texelSize) {
        if (size < 0) {
            size = texelSize;
        } else if (texelSize != size) {
            // One array, one size. GroundTextures hands out a single size, so
            // this is a guard against that changing rather than a live case.
            throw new IllegalStateException("texture size " + texelSize + " after " + size);
        }
        Integer known = layers.get(texels);
        if (known != null) {
            return known;
        }
        int layer = order.size();
        layers.put(texels, layer);
        order.add(texels);
        return layer;
    }

    synchronized int size() {
        return size;
    }

    synchronized int count() {
        return order.size();
    }

    /** The texels of layer {@code i}. */
    synchronized int[] layer(int i) {
        return order.get(i);
    }
}
