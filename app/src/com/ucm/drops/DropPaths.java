package com.ucm.drops;

import com.ucm.FileNames;
import com.ucm.toml.Layers;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Where the drop tables live, as configured rather than as assumed.
 *
 * <p>The server this was first built for keeps them in {@code data/npcs/drops/eco} and {@code
 * .../pvp}, and picks one from {@code World.isEco()}. That is a convention of one server, not a
 * property of the format, so none of it is hardcoded: a slot is a name and a folder, and a setup is
 * any one to three of them. Someone with a single {@code drops/} folder, or one who calls their
 * worlds something else entirely, configures it and the editor does not care.
 *
 * <p>Exactly one slot is required. The other two are optional, which is what lets the same editor
 * serve a one-world server and a three-world one without a mode switch.
 */
public final class DropPaths {

    /**
     * The three configurable worlds.
     *
     * <p>Names are no longer fixed - "eco" and "pvp" are one server's words, and the labels come
     * from Settings so anyone can call them what they like. The constants stay as stable
     * identifiers for stored preferences; only what the user sees is configurable.
     */
    public enum Slot {
        ECO("eco", 0),
        PVP("pvp", 1),
        CUSTOM("custom", 2);

        public final String key;
        public final int index;

        Slot(String key, int index) {
            this.key = key;
            this.index = index;
        }

        /** Whatever this world is called in Settings. */
        public String label() {
            return com.ucm.Settings.worldName(index);
        }
    }

    private final Map<Slot, File> folders = new LinkedHashMap<>();

    /**
     * The TOML cache, for item names and icons. Optional, and deliberately not a {@link Slot}: a
     * world is somewhere tables are read from and written to, and this is neither. Modelling it as
     * a fourth slot would put it in the world switcher and make it a save target, which is exactly
     * wrong.
     */
    private File cache;

    /**
     * Where the in-game drop viewer's flattened copies live, keyed by NPC id.
     *
     * <p>Optional and separate for the same reason as the cache: it is not a world, and a server
     * that does not use this scheme should not be asked to name one. When it is set, saving a table
     * also refreshes the viewer copy for every NPC id that table covers.
     */
    private File viewer;

    public void setViewer(File folder) {
        this.viewer = folder == null || folder.getPath().isEmpty() ? null : folder;
    }

    public File viewer() {
        return viewer;
    }

    public boolean hasViewer() {
        return viewer != null && viewer.isDirectory();
    }

    /** The viewer copy for one NPC id. */
    public File viewerFileFor(int npcId) {
        return viewer == null ? null : new File(viewer, npcId + ".json");
    }

    /**
     * The obvious sibling of a world folder, if it exists.
     *
     * <p>On the layout this was built against the three sit side by side - {@code drops/eco},
     * {@code drops/pvp}, {@code drops/newDrops}. Offered as a default in the dialog, never assumed.
     */
    public static File guessViewer(File worldFolder) {
        if (worldFolder == null) return null;
        File parent = worldFolder.getParentFile();
        if (parent == null) return null;
        File candidate = new File(parent, "newDrops");
        return candidate.isDirectory() ? candidate : null;
    }

    /**
     * Where mystery box tables live.
     *
     * <p>Optional and separate from the {@link Slot}s, for the same reason the cache and the viewer
     * are: it is not a world. A server can have {@code npcs/drops/eco} and {@code npcs/drops/pvp}
     * but a single {@code items/mystery_boxes} shared by both, so a fourth slot would put it in the
     * world switcher and make it a save target of whichever world happened to be selected.
     */
    private File boxes;

    public void setBoxes(File folder) {
        this.boxes = folder == null || folder.getPath().isEmpty() ? null : folder;
    }

    public File boxes() {
        return boxes;
    }

    public boolean hasBoxes() {
        return boxes != null && boxes.isDirectory();
    }

    public DropPaths() {}

    public DropPaths(DropPaths other) {
        folders.putAll(other.folders);
        cache = other.cache;
        // Both of these used to be dropped on the floor here, so a copy taken
        // to edit settings came back having quietly cleared them.
        viewer = other.viewer;
        boxes = other.boxes;
    }

    /** Accepts any folder {@code ItemCache} can find a toml root under. */
    public void setCache(File chosen) {
        this.cache = chosen == null || chosen.getPath().isEmpty() ? null : chosen;
    }

    public File cache() {
        return cache;
    }

    /** The resolved toml root, or null when unset or not a cache. */
    public File cacheRoot() {
        return cache == null ? null : com.ucm.item.ItemCache.findTomlRoot(cache);
    }

    public boolean hasCache() {
        return cacheRoot() != null;
    }

    /** How many stock item TOMLs a candidate cache holds, or -1 if it is not one. */
    public static int itemCount(File chosen) {
        File root = com.ucm.item.ItemCache.findTomlRoot(chosen);
        if (root == null) return -1;
        String[] names =
                new File(new File(root, Layers.STOCK), "item").list((d, n) -> n.endsWith(".toml"));
        return names == null ? 0 : names.length;
    }

    /** Sets or clears a slot. A blank or non-existent folder clears it. */
    public void set(Slot slot, File folder) {
        if (folder == null || folder.getPath().isEmpty()) folders.remove(slot);
        else folders.put(slot, folder);
    }

    public File get(Slot slot) {
        return folders.get(slot);
    }

    public boolean has(Slot slot) {
        File f = folders.get(slot);
        return f != null && f.isDirectory();
    }

    /** The slots that point at a real folder, in enum order. */
    public List<Slot> configured() {
        List<Slot> out = new ArrayList<>();
        for (Slot s : Slot.values()) if (has(s)) out.add(s);
        return out;
    }

    /** Usable once any one slot resolves. */
    public boolean isUsable() {
        return !configured().isEmpty();
    }

    /** How many {@code .json} tables a folder holds, or -1 if it is not a folder. */
    public static int tableCount(File folder) {
        if (folder == null || !folder.isDirectory()) return -1;
        String[] names = folder.list((d, n) -> n.endsWith(".json"));
        return names == null ? 0 : names.length;
    }

    /**
     * The table file for an NPC in a slot.
     *
     * <p>Named by NPC rather than by id: that is how the folders are keyed, and it is also what
     * makes a table shareable between the ids in its {@code "ids"} array.
     */
    public File fileFor(Slot slot, String tableName) {
        File dir = folders.get(slot);
        return dir == null ? null : new File(dir, tableName + ".json");
    }

    /** The mystery box table file of that name, or null when no folder is set. */
    public File boxFileFor(String tableName) {
        return boxes == null ? null : new File(boxes, tableName + ".json");
    }

    /** Mystery box table names, without the extension, sorted. */
    public List<String> boxTableNames() {
        return namesIn(boxes);
    }

    /** Table names present in a slot, without the extension, sorted. */
    public List<String> tableNames(Slot slot) {
        return namesIn(folders.get(slot));
    }

    /**
     * The json files in a folder, named without the extension.
     *
     * <p>Deliberately not recursive. The server's loader walks subfolders, which is how a "held
     * back" folder tucked inside one still got loaded; listing only the top level here means the
     * editor shows exactly what it can edit.
     */
    private static List<String> namesIn(File dir) {
        List<String> out = new ArrayList<>();
        if (dir == null) return out;
        String[] names = dir.list((d, n) -> n.endsWith(".json"));
        if (names == null) return out;
        for (String n : names) out.add(FileNames.without(n, FileNames.JSON));
        out.sort(String.CASE_INSENSITIVE_ORDER);
        return out;
    }

    // --- persistence --------------------------------------------------------

    /** Writes back through Settings, so everything sees the same folders. */
    public void save(String editorId) {
        for (Slot s : Slot.values()) com.ucm.Settings.setWorldFolder(s.index, folders.get(s));
        com.ucm.Settings.setDropViewer(viewer);
        com.ucm.Settings.setMysteryBoxes(boxes);
    }

    /**
     * Reads the shared Settings rather than a private store.
     *
     * <p>These folders used to live under this editor's own preferences, which meant the cache was
     * recorded here and again under the Item Manager. There is one of each now; this is a view onto
     * it.
     */
    public static DropPaths load(String editorId) {
        DropPaths paths = new DropPaths();
        for (Slot s : Slot.values()) paths.set(s, com.ucm.Settings.worldFolder(s.index));
        paths.setCache(com.ucm.Settings.items());
        paths.setViewer(com.ucm.Settings.dropViewer());
        paths.setBoxes(com.ucm.Settings.mysteryBoxes());
        return paths;
    }

    /**
     * A best guess at the other two slots from one the user picked.
     *
     * <p>Only ever a suggestion shown in the dialog for them to accept or clear: guessing silently
     * would be how someone ends up writing pvp tables into a folder they never named.
     */
    public static DropPaths guessSiblings(File picked) {
        DropPaths guess = new DropPaths();
        if (picked == null || !picked.isDirectory()) return guess;

        String name = picked.getName().toLowerCase();
        File parent = picked.getParentFile();
        if (parent == null) {
            guess.set(Slot.CUSTOM, picked);
            return guess;
        }

        if (name.equals("eco") || name.equals("pvp")) {
            guess.set(Slot.ECO, new File(parent, "eco"));
            guess.set(Slot.PVP, new File(parent, "pvp"));
            // Drop whichever does not actually exist.
            for (Slot s : new Slot[] {Slot.ECO, Slot.PVP}) {
                if (!guess.has(s)) guess.set(s, null);
            }
            return guess;
        }

        // A parent folder that contains eco/ and pvp/ - "npcs/drops" itself.
        File eco = new File(picked, "eco"), pvp = new File(picked, "pvp");
        if (eco.isDirectory() || pvp.isDirectory()) {
            if (eco.isDirectory()) guess.set(Slot.ECO, eco);
            if (pvp.isDirectory()) guess.set(Slot.PVP, pvp);
            return guess;
        }

        guess.set(Slot.CUSTOM, picked);
        return guess;
    }
}
