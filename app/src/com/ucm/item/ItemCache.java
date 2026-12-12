package com.ucm.item;

import com.ucm.FileNames;
import com.ucm.model.rl.ModelDefinition;
import com.ucm.model.rl.ModelLoader;
import com.ucm.toml.Layers;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * The item and model data of one cache, layered {@code 1_patches} over {@code 0_jagex} exactly as
 * the sprite source does.
 *
 * <p>A patch file is a whole definition, not a set of overrides - the packer replaces the entry
 * with it - so once one exists the stock entry underneath is not read at all. Only an item that has
 * no patch yet shows stock values, and saving it writes the whole thing. <strong>Writes only ever
 * touch the patch layer</strong> - the stock dump is never modified, so reverting an item is
 * deleting its patch file.
 */
public final class ItemCache {

    private final File tomlRoot;
    private final ModelLoader modelLoader = new ModelLoader();
    private final Map<Integer, ModelDefinition> modelCache = new LinkedHashMap<>();
    private final Map<Integer, byte[]> modelBytes = new LinkedHashMap<>();

    public ItemCache(File tomlRoot) {
        this.tomlRoot = tomlRoot;
    }

    /** Locates the folder holding {@code 0_jagex} / {@code 1_patches}. */
    public static File findTomlRoot(File chosen) {
        if (chosen == null) return null;
        for (String rel : new String[] {"", "toml", "cache/toml", "data/cache/toml"}) {
            File root = rel.isEmpty() ? chosen : new File(chosen, rel);
            if (new File(new File(root, Layers.STOCK), "item").isDirectory()) return root;
        }
        return null;
    }

    public File tomlRoot() {
        return tomlRoot;
    }

    /**
     * Layer folders in application order. The dump uses a "0_" prefix for the stock cache and "1_"
     * for everything layered over it, applied in name order - so later names win. Hardcoding just
     * 0_jagex and 1_patches hid whole layers: 1_pets alone carries 176 items.
     */
    public List<String> layers() {
        return com.ucm.toml.Layers.under(tomlRoot);
    }

    /**
     * The ids each layer's item folder holds, listed once per folder.
     *
     * <p>Asking the filesystem {@code isFile()} per layer per item is seven stats for every item,
     * and a name-index rebuild does it 31,176 times. One listing per layer answers all of them, and
     * the folder's own timestamp says when it has to be taken again - so an item saved during the
     * session still shows up.
     */
    private final Map<String, long[]> layerStamps = new HashMap<>();

    private final Map<String, java.util.Set<Integer>> layerIds = new HashMap<>();

    /**
     * How long a listing is trusted before its folder is stat-ed again.
     *
     * <p>The stat is a tenth of a listing but this is asked six times per item, which on a full
     * pass is 0.38ms of the 0.85ms an item costs. Anything this app writes calls {@link
     * #forgetLayers()} and is seen immediately; the timer is only for a folder something else
     * changed underneath us.
     */
    private static final long LISTING_TTL = 1000;

    private java.util.Set<Integer> idsIn(String layer) {
        File dir = new File(tomlRoot, layer + "/item");
        long now = System.currentTimeMillis();
        long[] stamp = layerStamps.get(layer);
        java.util.Set<Integer> held = layerIds.get(layer);
        if (held != null && stamp != null && now - stamp[1] < LISTING_TTL) return held;

        long modified = dir.lastModified();
        if (held != null && stamp != null && stamp[0] == modified) {
            stamp[1] = now;
            return held;
        }

        java.util.Set<Integer> ids = new java.util.HashSet<>();
        File[] kids = dir.listFiles();
        if (kids != null) {
            for (File f : kids) {
                String n = f.getName();
                if (!n.endsWith(".toml")) continue;
                try {
                    ids.add(Integer.parseInt(FileNames.without(n, FileNames.TOML)));
                } catch (NumberFormatException ignored) {
                    /* not an item file */
                }
            }
        }
        layerStamps.put(layer, new long[] {modified, now});
        layerIds.put(layer, ids);
        return ids;
    }

    /** Drops the cached listings, for after this app writes an item file. */
    private void forgetLayers() {
        layerStamps.clear();
        layerIds.clear();
    }

    /** The highest-priority patch layer that defines this item, or null. */
    private String owningPatchLayer(int id) {
        String owner = null;
        for (String layer : layers()) {
            if (com.ucm.toml.Layers.isStock(layer)) continue;
            if (idsIn(layer).contains(id)) owner = layer;
        }
        return owner;
    }

    /**
     * Where an edit is written: back into the layer that already defines the item, so a pet stays
     * in 1_pets rather than gaining a 1_patches override that a later layer might win over.
     * Stock-only items go to 1_patches. 0_jagex is never a target.
     */
    private File writeTargetFor(int id) {
        String owner = owningPatchLayer(id);
        return itemFile(owner == null ? com.ucm.toml.Layers.patchTarget(tomlRoot) : owner, id);
    }

    /** The stock layer's name, or the conventional one when there is none. */
    private String stockLayer() {
        String stock = com.ucm.toml.Layers.stock(tomlRoot.toPath());
        return stock == null ? Layers.STOCK : stock;
    }

    private File itemFile(String layer, int id) {
        return new File(tomlRoot, layer + "/item/" + id + ".toml");
    }

    private File modelFile(String layer, int id) {
        return new File(tomlRoot, layer + "/model/" + id + ".bin");
    }

    // --- item ids -----------------------------------------------------------

    /** Every item id present in either layer, ascending. */
    public List<Integer> itemIds() {
        TreeSet<Integer> ids = new TreeSet<>();
        for (String layer : layers()) {
            File[] kids = new File(tomlRoot, layer + "/item").listFiles();
            if (kids == null) continue;
            for (File f : kids) {
                String n = f.getName();
                if (!n.endsWith(".toml")) continue;
                try {
                    ids.add(Integer.parseInt(FileNames.without(n, FileNames.TOML)));
                } catch (NumberFormatException ignored) {
                    /* not an item file */
                }
            }
        }
        return new ArrayList<>(ids);
    }

    public boolean isPatched(int id) {
        return owningPatchLayer(id) != null;
    }

    // --- reading ------------------------------------------------------------

    private static ItemToml read(File f) throws IOException {
        return ItemToml.parse(
                f.isFile()
                        ? new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8)
                        : "");
    }

    /** Stock and patch layers for one item, with the patch winning per key. */
    public ItemEntry load(int id) throws IOException {
        // Worked out once and handed on: writeTargetFor used to ask for the
        // owner again, so every item resolved its layer stack twice.
        String owner = owningPatchLayer(id);
        File target =
                itemFile(owner == null ? com.ucm.toml.Layers.patchTarget(tomlRoot) : owner, id);
        return new ItemEntry(
                id,
                read(itemFile(stockLayer(), id)),
                read(owner == null ? target : itemFile(owner, id)),
                target,
                this::forgetLayers);
    }

    /**
     * A model by id, patch layer first. Returns null when the model is absent or malformed - a
     * handful of hand-made models in 1_patches are rejected even by RuneLite's own loader, and the
     * editor should stay usable rather than fall over on them.
     */
    public ModelDefinition model(int id) {
        if (modelCache.containsKey(id)) return modelCache.get(id);
        ModelDefinition def = freshModel(id);
        modelCache.put(id, def);
        return def;
    }

    /**
     * The same model, decoded again rather than shared.
     *
     * <p>{@code ItemSpriteFactory} resizes, recolours and retextures whatever definition it is
     * handed, so a shared instance would compound those edits every time an icon was drawn - the
     * item would creep further from itself on each render. Decoding is cheap; the file read is what
     * is worth caching, so that is what is cached.
     */
    public ModelDefinition freshModel(int id) {
        byte[] data = modelData(id);
        if (data == null) return null;
        try {
            return modelLoader.load(id, data);
        } catch (Exception | StackOverflowError ex) {
            return null;
        }
    }

    /** Encoded bytes from the highest-priority layer that actually decodes. */
    private byte[] modelData(int id) {
        if (modelBytes.containsKey(id)) return modelBytes.get(id);
        byte[] chosen = null;
        List<String> ordered = new ArrayList<>(layers());
        java.util.Collections.reverse(ordered);
        for (String layer : ordered) {
            File f = modelFile(layer, id);
            if (!f.isFile()) continue;
            try {
                byte[] data = Files.readAllBytes(f.toPath());
                modelLoader.load(id, data); // parsed only to prove it decodes
                chosen = data;
                break;
            } catch (Exception | StackOverflowError ex) {
                // a hand-made model even RuneLite's loader rejects; try the
                // layer below rather than leaving the editor with nothing
            }
        }
        modelBytes.put(id, chosen);
        return chosen;
    }

    /** One item, its two layers, and the edits made to the patch. */
    public static final class ItemEntry {
        public final int id;
        private final ItemToml base;
        private ItemToml patch;
        private final File patchFile;
        private boolean dirty;

        /** Told when a file appears, so the layer listings are taken again. */
        private final Runnable onSaved;

        /**
         * Whether the patch layer already holds this item, and so is the whole definition rather
         * than a set of edits over the stock one.
         *
         * <p>The packer replaces an entry with the winning file and consults nothing underneath it,
         * so once a patch file exists the stock entry is not what the game reads and must not be
         * what this shows. It is often not even the same item: {@code 1_patches/item/30477.toml} is
         * a Training amulet written over a stock "Raging echoes bronze trophy", and falling through
         * to that trophy is how deleting the amulet's two recolours made five unrelated ones
         * appear.
         */
        private boolean whole;

        ItemEntry(int id, ItemToml base, ItemToml patch, File patchFile, Runnable onSaved) {
            this.id = id;
            this.base = base;
            this.patch = patch;
            this.patchFile = patchFile;
            this.onSaved = onSaved;
            this.whole = patchFile != null && patchFile.isFile();
        }

        // reads: the patch alone once it owns the entry, otherwise stock under it
        public String raw(String key) {
            String v = patch.getRaw(key);
            return v != null || whole ? v : base.getRaw(key);
        }

        public Integer getInt(String key) {
            Integer v = patch.getInt(key);
            return v != null || whole ? v : base.getInt(key);
        }

        public String getString(String key) {
            String v = patch.getString(key);
            return v != null || whole ? v : base.getString(key);
        }

        public List<int[]> pairs(String key) {
            return patch.has(key) || whole ? patch.getPairs(key) : base.getPairs(key);
        }

        /** The keys the entry has: the patch's alone once it owns it. */
        public java.util.Set<String> keys() {
            java.util.LinkedHashSet<String> all = new java.util.LinkedHashSet<>(patch.keys());
            if (!whole) {
                all.addAll(base.keys());
            }
            return all;
        }

        public boolean isPatchedKey(String key) {
            return patch.has(key);
        }

        // writes: always into the patch
        public void set(String key, String rawValue) {
            patch.setRaw(key, rawValue);
            dirty = true;
        }

        /**
         * Sets [key] as though the entry had it when read: not an edit, so nothing is dirty. For a
         * value the file cannot tell and something else can, such as a packed item's Tradeable,
         * which the server decides.
         */
        public void assume(String key, String rawValue) {
            patch.setRaw(key, rawValue);
        }

        public void setPairs(String key, List<int[]> pairs) {
            if (pairs.isEmpty()) patch.removeKey(key);
            else patch.setRaw(key, ItemToml.formatPairs(pairs));
            dirty = true;
        }

        /** Ensures the patch carries an id line, which every patch file has. */
        public void ensureIdentity() {
            if (!patch.has("id")) patch.setRaw("id", String.valueOf(id));
        }

        public boolean isDirty() {
            return dirty;
        }

        public File patchFile() {
            return patchFile;
        }

        public String patchText() {
            return patch.serialize();
        }

        public void revert(String text) {
            patch = ItemToml.parse(text);
            dirty = true;
        }

        /**
         * Writes the patch layer's file - a whole definition, never a diff.
         *
         * <p>The packer replaces the entry with this file and consults nothing underneath it, so a
         * file carrying only the keys that were edited is an item with no model, no name and no
         * cost. Making two slayer helmets tradeable wrote {@code id} and {@code is_tradeable}, and
         * 11864 packed to two bytes.
         *
         * <p>Only when the file is new: an existing patch is somebody's definition and may leave
         * fields out deliberately - a noted item carries a template and no model of its own - so it
         * is written back as it stands, with the edits applied.
         */
        public void save() throws IOException {
            ensureIdentity();
            File parent = patchFile.getParentFile();
            if (parent != null && !parent.isDirectory()) {
                if (!parent.mkdirs()) {
                    throw new IOException("Could not create " + parent);
                }
                // A layer folder that did not exist a moment ago does now, and
                // the held listings are only as fine as the filesystem clock.
                com.ucm.toml.Layers.forget();
            }
            ItemToml written = toWrite();
            Files.write(patchFile.toPath(), written.serialize().getBytes(StandardCharsets.UTF_8));
            // What is held now matches what is on disk: the file is the whole
            // definition, so the stock entry stops being consulted here too.
            // Without this, deleting a field right after the first save would
            // fall back to stock again for the rest of the session.
            patch = written;
            whole = true;
            dirty = false;
            // A brand new patch file changes which layer owns this item, and
            // the listings that answer that are held for a second at a time.
            if (onSaved != null) onSaved.run();
        }

        /**
         * The text a file for this item has to hold to stand on its own.
         *
         * <p>For an item that already lives in a patch layer that is the patch itself, which is
         * already a whole definition. For a stock one it is the stock entry with the edits applied.
         */
        public String completeText() {
            return toWrite().serialize();
        }

        private ItemToml toWrite() {
            if (patchFile.isFile() || base.keys().isEmpty()) {
                return patch;
            }
            ItemToml out = ItemToml.parse(base.serialize());
            for (String key : patch.keys()) {
                out.setRaw(key, patch.getRaw(key));
            }
            return out;
        }
    }
}
