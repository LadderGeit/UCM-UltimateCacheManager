package com.ucm.test;

import com.ucm.item.ItemCache;
import com.ucm.model.rl.ModelDefinition;

import java.io.File;

/**
 * Reports how much of an item's look comes from textures rather than flat face colours.
 *
 * <p>java -cp out com.ucm.test.TextureAudit &lt;tomlRoot&gt; [id ...]
 *
 * <p>The renderer currently draws {@code faceColors} only, so any face carrying a texture is being
 * shown as a flat colour. This says how many faces that is, which is the difference between "close
 * enough" and "does not look like the item at all".
 */
public final class TextureAudit {

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            System.out.println("usage: <tomlRoot> [id ...]");
            return;
        }
        ItemCache cache = new ItemCache(new File(args[0]));

        if (args.length > 1) {
            System.out.printf(
                    "%-8s %-26s %8s %8s %8s%n", "id", "name", "faces", "textured", "share");
            for (int a = 1; a < args.length; a++) report(cache, Integer.parseInt(args[a]));
            return;
        }

        // No ids given: sweep everything and say how widespread textures are.
        int items = 0, withTexture = 0;
        long faces = 0, texturedFaces = 0;
        for (Integer id : cache.itemIds()) {
            ItemCache.ItemEntry e = cache.load(id);
            Integer modelId = e.getInt("inventory_model");
            if (modelId == null) continue;
            ModelDefinition m = cache.model(modelId);
            if (m == null || m.faceCount == 0) continue;
            items++;
            faces += m.faceCount;
            int t = texturedFaces(m);
            texturedFaces += t;
            if (t > 0) withTexture++;
        }
        System.out.printf("items with a usable model : %,d%n", items);
        System.out.printf(
                "items using textures      : %,d  (%.1f%%)%n",
                withTexture, 100.0 * withTexture / Math.max(1, items));
        System.out.printf("faces total               : %,d%n", faces);
        System.out.printf(
                "faces that are textured   : %,d  (%.1f%%)%n",
                texturedFaces, 100.0 * texturedFaces / Math.max(1, faces));
    }

    private static void report(ItemCache cache, int id) throws Exception {
        ItemCache.ItemEntry e = cache.load(id);
        Integer modelId = e.getInt("inventory_model");
        if (modelId == null) {
            System.out.printf("%-8d %-26s  (no inventory_model)%n", id, name(e));
            return;
        }
        ModelDefinition m = cache.model(modelId);
        if (m == null) {
            System.out.printf("%-8d %-26s  (model %d unreadable)%n", id, name(e), modelId);
            return;
        }
        int textured = texturedFaces(m);
        System.out.printf(
                "%-8d %-26s %8d %8d %7.1f%%%n",
                id, name(e), m.faceCount, textured, 100.0 * textured / Math.max(1, m.faceCount));
    }

    private static int texturedFaces(ModelDefinition m) {
        if (m.faceTextures == null) return 0;
        int n = 0;
        for (short t : m.faceTextures) if (t != -1) n++;
        return n;
    }

    private static String name(ItemCache.ItemEntry e) {
        String n = e.getString("name");
        if (n == null) return "(unnamed)";
        return n.length() > 26 ? n.substring(0, 26) : n;
    }
}
