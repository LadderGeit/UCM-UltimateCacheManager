package com.ucm.toml;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The interface folders of a layered cache, resolved into one list of widgets.
 *
 * <p>The dump is layered the same way the item cache is: {@code 0_jagex} holds the stock widgets
 * and every {@code 1_*} folder patches over it in name order, so the last layer to define a widget
 * is the one the game gets. Reading a single folder shows you half the picture - point it at the
 * stock layer and your own widgets are missing entirely, point it at the patch layer and the 900
 * you did not customise are.
 *
 * <p>Writes always go to the patch layer, never to {@code 0_jagex} - the same rule the Item Manager
 * follows, and for the same reason: the stock layer is the thing your patches are defined against,
 * so editing it in place makes the diff meaningless and cannot be undone by deleting a patch.
 *
 * <p>A server's packed cache is the other shape ({@link #packed}): its game interfaces in a view's
 * {@code 0_jagex}, and its own in its {@code customs/interfaces}, named {@code <id> <name>.toml}.
 * There the custom folder is the patch layer, matched to the game's by id, and each widget keeps
 * the file it has; a new one is written as {@code <id>.toml}, which the server reads the same way.
 */
public final class InterfaceLayers {

    /** Where edits land when the widget being edited came from somewhere else. */
    private static final String DEFAULT_PATCH_LAYER = Layers.DEFAULT_PATCH;

    /** The patch layer's name in a packed cache: the server's folder, as people know it. */
    public static final String CUSTOMS = "customs/interfaces";

    /**
     * In a packed cache: interfaces the server packs from somewhere other than customs/interfaces
     * (a server's own binary files, customs/teleport here). They are in the cache it builds and not
     * in the vanilla one, so they are the server's; shown as it built them, and not saved here.
     */
    public static final String PACKED_ELSEWHERE = "packed by the server";

    private final File root;
    private final List<String> layerNames = new ArrayList<>();

    /** Widget file name to the layer that wins it. */
    private final Map<String, String> owner = new LinkedHashMap<>();

    private final String patchLayer;

    /**
     * In a packed cache: the custom folder, and each custom widget's own file by its "<id>.toml"
     * name.
     */
    private final File customDir;

    private final Map<String, File> customFiles = new HashMap<>();

    /**
     * In a packed cache: the vanilla cache's interface ids, or null when unknown (then all are the
     * game's).
     */
    private final java.util.Set<Integer> vanillaIds;

    private InterfaceLayers(File root) {
        this.root = root;
        this.customDir = null;
        this.vanillaIds = null;

        File[] dirs =
                root.listFiles(f -> f.isDirectory() && new File(f, "interface").isDirectory());
        if (dirs != null) {
            Arrays.sort(dirs, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
            for (File d : dirs) layerNames.add(d.getName());
        }

        // Later layers win, so walking in order and overwriting leaves the
        // winner in place - the same rule npc_drops and ItemCache apply.
        Map<String, String> resolved = new TreeMap<>(InterfaceLayers::compareWidgetFiles);
        for (String layer : layerNames) {
            String[] files =
                    new File(new File(root, layer), "interface")
                            .list((d, n) -> n.toLowerCase().endsWith(".toml"));
            if (files == null) continue;
            for (String f : files) resolved.put(f, layer);
        }
        owner.putAll(resolved);

        String last = null;
        for (String layer : layerNames) if (!Layers.isStock(layer)) last = layer;
        this.patchLayer = last == null ? DEFAULT_PATCH_LAYER : last;
    }

    private InterfaceLayers(
            File root, String stock, File customDir, java.util.Set<Integer> vanillaIds) {
        this.root = root;
        this.customDir = customDir;
        this.vanillaIds = vanillaIds;
        this.patchLayer = CUSTOMS;
        layerNames.add(stock);
        layerNames.add(PACKED_ELSEWHERE);
        layerNames.add(CUSTOMS);
        // The view holds the cache the server built, the game's interfaces and the server's own
        // alike: the vanilla
        // cache says which are the game's. 1101 (customs/teleport) and 1103 (customs/interfaces)
        // were listed as
        // vanilla before, and 1103 twice (2026-11-28).
        Map<String, String> resolved = new TreeMap<>(InterfaceLayers::compareWidgetFiles);
        String[] files =
                new File(new File(root, stock), "interface")
                        .list((d, n) -> n.toLowerCase().endsWith(".toml"));
        if (files != null)
            for (String f : files) resolved.put(f, isGames(f) ? stock : PACKED_ELSEWHERE);
        File[] custom = customDir.listFiles((d, n) -> n.toLowerCase().endsWith(".toml"));
        if (custom != null) {
            Arrays.sort(custom);
            for (File f : custom) {
                Integer id = leadingId(f.getName());
                if (id == null || customFiles.containsKey(id + ".toml")) continue;
                customFiles.put(id + ".toml", f);
                resolved.put(id + ".toml", CUSTOMS);
            }
        }
        owner.putAll(resolved);
    }

    /**
     * Resolves a chosen folder into a layered cache, or null if it is not one.
     *
     * @param chosen the toml root, or any layer's {@code interface} folder - both are accepted,
     *     because the setting predates layering and people have it pointed at whichever layer they
     *     were working in
     */
    public static InterfaceLayers of(File chosen) {
        if (chosen == null) return null;
        if (isRoot(chosen)) return new InterfaceLayers(chosen);
        // .../<layer>/interface  ->  up two is the root
        File parent = chosen.getParentFile();
        File grandparent = parent == null ? null : parent.getParentFile();
        if (grandparent != null && isRoot(grandparent)) return new InterfaceLayers(grandparent);
        return null;
    }

    /**
     * A server's packed cache: the game's interfaces in the view at [viewRoot] (its stock layer),
     * the server's own in [customDir] (customs/interfaces), which wins where both have an id.
     */
    public static InterfaceLayers packed(File viewRoot, File customDir) {
        return packed(viewRoot, customDir, null);
    }

    /**
     * The same, with the vanilla cache's interface ids: the view's others are the server's, under
     * {@link #PACKED_ELSEWHERE} unless customs/interfaces has them.
     */
    public static InterfaceLayers packed(
            File viewRoot, File customDir, java.util.Set<Integer> vanillaIds) {
        String stock = Layers.stock(viewRoot.toPath());
        return new InterfaceLayers(
                viewRoot, stock == null ? Layers.STOCK : stock, customDir, vanillaIds);
    }

    /**
     * Whether the view's [fileName] is one of the game's interfaces (true when that is not known).
     */
    private boolean isGames(String fileName) {
        Integer id = idOf(fileName);
        return vanillaIds == null || id == null || vanillaIds.contains(id);
    }

    /**
     * True for an interface the server packs from outside customs/interfaces, which is not saved
     * here.
     */
    public boolean packedElsewhere(String widgetName) {
        return PACKED_ELSEWHERE.equals(owner.get(widgetName));
    }

    private static boolean isRoot(File f) {
        return f.isDirectory() && new File(new File(f, Layers.STOCK), "interface").isDirectory();
    }

    public File root() {
        return root;
    }

    public List<String> layerNames() {
        return layerNames;
    }

    /** True for a server's packed cache, whose patch layer is its customs/interfaces. */
    public boolean isPacked() {
        return customDir != null;
    }

    /** The stock layer's name, or null when this cache has none. */
    public String stockName() {
        for (String layer : layerNames) if (Layers.isStock(layer)) return layer;
        return null;
    }

    /** Widget file names, numerically ordered, one entry per id. */
    public List<String> widgetNames() {
        return new ArrayList<>(owner.keySet());
    }

    /**
     * The widget files one layer holds, whether or not it wins them.
     *
     * <p>{@link #widgetNames} answers what the cache resolves to, which is what you edit. This
     * answers what a layer actually contains - the only way to reach the stock version of a widget
     * you have already patched, since the resolved list always hands back the patch.
     */
    public List<String> widgetNamesIn(String layer) {
        if (isPacked() && CUSTOMS.equals(layer)) {
            List<String> out = new ArrayList<>(customFiles.keySet());
            out.sort(InterfaceLayers::compareWidgetFiles);
            return out;
        }
        if (isPacked() && PACKED_ELSEWHERE.equals(layer)) {
            List<String> out = new ArrayList<>();
            for (Map.Entry<String, String> e : owner.entrySet())
                if (layer.equals(e.getValue())) out.add(e.getKey());
            return out;
        }
        String[] files =
                new File(new File(root, layer), "interface")
                        .list((d, n) -> n.toLowerCase().endsWith(".toml"));
        List<String> out = new ArrayList<>();
        if (files != null) {
            for (String f : files) if (!isPacked() || isGames(f)) out.add(f);
            out.sort(InterfaceLayers::compareWidgetFiles);
        }
        return out;
    }

    /** The file for a widget in a named layer, whether or not that layer wins it. */
    public File fileIn(String layer, String widgetName) {
        if (isPacked() && CUSTOMS.equals(layer)) return customFiles.get(widgetName);
        if (isPacked() && PACKED_ELSEWHERE.equals(layer)) layer = stockName();
        File f = new File(new File(new File(root, layer), "interface"), widgetName);
        return f.isFile() ? f : null;
    }

    /** Which layer supplies this widget. */
    public String layerOf(String widgetName) {
        return owner.get(widgetName);
    }

    /** The file to read a widget from. */
    public File fileFor(String widgetName) {
        String layer = owner.get(widgetName);
        if (layer == null) return null;
        if (isPacked() && CUSTOMS.equals(layer)) return customFiles.get(widgetName);
        if (isPacked() && PACKED_ELSEWHERE.equals(layer)) layer = stockName();
        return new File(new File(new File(root, layer), "interface"), widgetName);
    }

    /** Where an edit to this widget should be written. */
    public File targetFor(String widgetName) {
        if (isPacked()) {
            File existing = customFiles.get(widgetName);
            return existing != null ? existing : new File(customDir, widgetName);
        }
        return new File(new File(new File(root, patchLayer), "interface"), widgetName);
    }

    /** True when editing this widget will create a patch rather than update one. */
    public boolean wouldCreatePatch(String widgetName) {
        return !patchLayer.equals(owner.get(widgetName));
    }

    public String patchLayer() {
        return patchLayer;
    }

    /** How many widgets each layer actually supplies, for the status line. */
    public Map<String, Integer> winsPerLayer() {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (String layer : layerNames) counts.put(layer, 0);
        for (String layer : owner.values()) counts.merge(layer, 1, Integer::sum);
        return counts;
    }

    /** Numeric where possible, so 9.toml sorts before 100.toml. */
    static int compareWidgetFiles(String a, String b) {
        Integer ia = idOf(a), ib = idOf(b);
        if (ia != null && ib != null) return Integer.compare(ia, ib);
        if (ia != null) return -1;
        if (ib != null) return 1;
        return a.compareToIgnoreCase(b);
    }

    private static Integer idOf(String fileName) {
        int dot = fileName.lastIndexOf('.');
        String stem = dot < 0 ? fileName : fileName.substring(0, dot);
        try {
            return Integer.valueOf(stem);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * The id a server's file name starts with, as the server reads it: "1103 drop-viewer.toml" is
     * 1103.
     */
    private static Integer leadingId(String fileName) {
        String stem = fileName;
        int space = stem.indexOf(' ');
        if (space >= 0) stem = stem.substring(0, space);
        int dot = stem.indexOf('.');
        if (dot >= 0) stem = stem.substring(0, dot);
        try {
            return Integer.valueOf(stem);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
