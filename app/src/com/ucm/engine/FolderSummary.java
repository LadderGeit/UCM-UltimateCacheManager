package com.ucm.engine;

import com.ucm.item.ItemCache;
import com.ucm.toml.InterfaceLayers;
import com.ucm.toml.Layers;

import java.io.File;

/**
 * What a folder chosen in Settings holds, in a few words for the row beside it ("31,132 items"), or
 * nothing when it holds none of what that row wants - which is how Settings tells a right folder
 * from a wrong one before saving.
 */
final class FolderSummary {

    private FolderSummary() {}

    static String cache(File f) {
        File root = ItemCache.findTomlRoot(f);
        if (root == null) return "";
        String[] items =
                new File(new File(root, Layers.STOCK), "item").list((d, n) -> n.endsWith(".toml"));
        return String.format("%,d items", items == null ? 0 : items.length);
    }

    static String interfaces(File f) {
        // Say what the editor will actually list. Pointed at any layer of a cache it shows the
        // union, so reporting
        // the one folder's count would understate it by an order of magnitude.
        InterfaceLayers layers = InterfaceLayers.of(f);
        if (layers != null) {
            return String.format(
                    "%,d widgets across %d layers",
                    layers.widgetNames().size(), layers.layerNames().size());
        }
        String[] tomls = f.list((d, n) -> n.endsWith(".toml"));
        if (tomls != null && tomls.length > 0) {
            return String.format("%,d interface files", tomls.length);
        }
        String[] dirs = f.list((d, n) -> new File(d, n).isDirectory());
        return dirs == null || dirs.length == 0
                ? ""
                : String.format("%,d folders - open one that holds .toml files", dirs.length);
    }

    static String sprites(File f) {
        File root = ItemCache.findTomlRoot(f);
        File sprite = new File(root == null ? f : root, "sprite");
        String[] groups = sprite.list((d, n) -> new File(d, n).isDirectory());
        if (groups != null && groups.length > 0) {
            return String.format("%,d sprite groups", groups.length);
        }
        String[] pngs = f.list((d, n) -> n.endsWith(".png"));
        return pngs == null || pngs.length == 0 ? "" : String.format("%,d sprites", pngs.length);
    }

    static String dropTables(File f) {
        return jsonFiles(f, "drop tables");
    }

    static String viewer(File f) {
        return jsonFiles(f, "viewer files");
    }

    static String spawns(File f) {
        return jsonFiles(f, "spawn files");
    }

    static String boxes(File f) {
        return jsonFiles(f, "box tables");
    }

    private static String jsonFiles(File f, String what) {
        String[] json = f.list((d, n) -> n.endsWith(".json"));
        return json == null || json.length == 0 ? "" : String.format("%,d %s", json.length, what);
    }
}
