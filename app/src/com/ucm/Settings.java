package com.ucm;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.prefs.Preferences;

/**
 * Every folder the app needs, in one place.
 *
 * <p>They used to live per editor: the Item Manager kept its cache under its own recent-folders
 * list, the Drop Table Editor kept another copy, and the Drop editor already quietly borrowed the
 * Item Manager's as a default - a workaround for the same folder being stored twice. There is one
 * server cache now, and the editors that need it read it from here.
 *
 * <p>Optional overrides exist where a folder genuinely might differ: the Interface Editor can index
 * sprites from a single sprite folder rather than the cache, and the Item Manager can be pointed at
 * a second dump. Blank means "use the server cache", which is what almost everyone wants.
 */
public final class Settings {

    private static final Preferences ROOT =
            Preferences.userRoot().node(Prefs.NODE).node("settings");

    /** How many drop-table worlds can be configured. */
    public static final int WORLDS = 3;

    private static final String[] DEFAULT_WORLD_NAMES = {"Eco", "PvP", "Custom"};

    private Settings() {}

    // --- the server cache ----------------------------------------------------

    /**
     * The cache every editor reads, as a TOML root or the folder holding one. With a packed cache
     * chosen (and not switched off) it is UCM's TOML view of it ({@link
     * com.ucm.packed.PackedView}); otherwise the TOML cache below.
     */
    public static File cache() {
        return usePacked() ? com.ucm.packed.PackedView.home().toFile() : tomlCache();
    }

    /** The TOML cache (a packer's source tree), used when no packed cache is. */
    public static File tomlCache() {
        return get("cache");
    }

    public static void setCache(File f) {
        put("cache", f);
    }

    /**
     * The packed cache UCM shows: its folder, or a server folder holding the cache it builds
     * ({@link com.ucm.packed.PackedView#source}). Null when none is chosen.
     */
    public static File packedCache() {
        return get("packedCache");
    }

    public static void setPackedCache(File f) {
        put("packedCache", f);
    }

    /** Whether the packed cache is the one in use: whenever one is chosen, unless switched off. */
    public static boolean usePacked() {
        return packedCache() != null && ROOT.getBoolean("usePacked", true);
    }

    public static void setUsePacked(boolean on) {
        ROOT.putBoolean("usePacked", on);
    }

    /**
     * The packed cache's server paths set by hand ({@link com.ucm.packed.ServerLayout}), by key; a
     * path not in it is found from the server folder. For a server laid out differently from the
     * default layout.
     */
    public static java.util.Map<String, File> serverLayout() {
        java.util.Map<String, File> out = new java.util.LinkedHashMap<>();
        for (com.ucm.packed.ServerLayout.Key k : com.ucm.packed.ServerLayout.KEYS) {
            File f = get("layout." + k.id());
            if (f != null) out.put(k.id(), f);
        }
        return out;
    }

    /**
     * Sets every server path at once: a key missing from [paths], or null, goes back to being
     * found.
     */
    public static void setServerLayout(java.util.Map<String, File> paths) {
        for (com.ucm.packed.ServerLayout.Key k : com.ucm.packed.ServerLayout.KEYS) {
            put("layout." + k.id(), paths == null ? null : paths.get(k.id()));
        }
    }

    // --- interface editor ----------------------------------------------------

    public static File interfaces() {
        return get("interfaces");
    }

    public static void setInterfaces(File f) {
        put("interfaces", f);
    }

    /** Blank falls back to the server cache, which is where sprites usually are. */
    public static File sprites() {
        return orCache(get("sprites"));
    }

    public static File spritesOverride() {
        return get("sprites");
    }

    public static void setSprites(File f) {
        put("sprites", f);
    }

    // --- item editor ---------------------------------------------------------

    /** Blank falls back to the server cache. */
    public static File items() {
        return orCache(get("items"));
    }

    public static File itemsOverride() {
        return get("items");
    }

    public static void setItems(File f) {
        put("items", f);
    }

    // --- drop table editor ---------------------------------------------------

    /**
     * A world's display name. Editable, because "eco" and "pvp" are one server's words - somebody
     * running Main and Beta should be able to say so, and the editor's world switcher shows
     * whatever is set here.
     */
    public static String worldName(int index) {
        String stored = ROOT.get("world" + index + ".name", "").trim();
        if (!stored.isEmpty()) return stored;
        return index < DEFAULT_WORLD_NAMES.length
                ? DEFAULT_WORLD_NAMES[index]
                : "World " + (index + 1);
    }

    public static void setWorldName(int index, String name) {
        if (name == null || name.trim().isEmpty()) ROOT.remove("world" + index + ".name");
        else ROOT.put("world" + index + ".name", name.trim());
    }

    public static File worldFolder(int index) {
        return get("world" + index + ".path");
    }

    public static void setWorldFolder(int index, File f) {
        put("world" + index + ".path", f);
    }

    /** Indexes of the worlds that point at a real folder. */
    public static List<Integer> configuredWorlds() {
        List<Integer> out = new ArrayList<>();
        for (int i = 0; i < WORLDS; i++) {
            File f = worldFolder(i);
            if (f != null && f.isDirectory()) out.add(i);
        }
        return out;
    }

    /** Where the in-game drop viewer's per-NPC files live. Optional. */
    public static File dropViewer() {
        return get("dropViewer");
    }

    public static void setDropViewer(File f) {
        put("dropViewer", f);
    }

    /**
     * Where mystery box tables live. Optional.
     *
     * <p>Not a world. A server splits its npc drops per world and keeps one set of box tables
     * beside them, so this is stored once rather than per world.
     */
    public static File mysteryBoxes() {
        return get("mysteryBoxes");
    }

    public static void setMysteryBoxes(File f) {
        put("mysteryBoxes", f);
    }

    /**
     * Where npc spawns live. Blank derives it from the cache.
     *
     * <p>The derivation - up out of {@code data/cache/toml} and back down into {@code npcs/spawns}
     * - is one server's layout, not a standard. It stays as the default because it is right for
     * that layout and costs nothing to try, but anything laid out differently needs to be able to
     * say so rather than lose the map editor's spawn support entirely.
     */
    public static File npcSpawns() {
        return get("npcSpawns");
    }

    public static void setNpcSpawns(File f) {
        put("npcSpawns", f);
    }

    /** Where ground item spawns live. Blank derives it from the cache. */
    public static File itemSpawns() {
        return get("itemSpawns");
    }

    public static void setItemSpawns(File f) {
        put("itemSpawns", f);
    }

    /**
     * The server's {@code item_info.json}, holding equipment bonuses.
     *
     * <p>Blank derives it from the cache - out of {@code data/cache/toml} and back down into {@code
     * data/items} - the same way npc spawns are found, and for the same reason: it is right for the
     * layout this was written against and costs one {@code isFile} when it is not. Anything laid
     * out differently can say so here rather than lose the stats panel.
     */
    public static File itemStats() {
        return get("itemStats");
    }

    public static void setItemStats(File f) {
        put("itemStats", f);
    }

    /**
     * The game client's injected jar, for the login screen editor.
     *
     * <p>Not derived from the cache the way the spawn folders are. The client is a separate
     * checkout that may be anywhere, and guessing wrong here means offering to patch the wrong
     * binary.
     */
    public static File clientJar() {
        return get("clientJar");
    }

    public static void setClientJar(File f) {
        put("clientJar", f);
    }

    // --- updates -------------------------------------------------------------

    /**
     * Whether to look for a newer version on start.
     *
     * <p>On by default and switchable off, because it is the only thing in the app that reaches the
     * network and somebody is entitled to say no to that without having to firewall the process.
     */
    public static boolean updateCheck() {
        return ROOT.getBoolean("updateCheck", true);
    }

    public static void setUpdateCheck(boolean on) {
        ROOT.putBoolean("updateCheck", on);
    }

    /**
     * The Customization tab's choices, as one JSON object. Kept whole and opaque here on purpose:
     * the page owns what each one means and its default, so a new option is a control on the page,
     * not a change to this class. A preferences value holds up to 8 KB, plenty for a page of
     * options.
     */
    public static String customize() {
        return ROOT.get("customize", "{}");
    }

    public static void setCustomize(String json) {
        if (json == null || json.isBlank()) ROOT.remove("customize");
        else ROOT.put("customize", json);
    }

    /** Where the version file lives, so it can be moved without a rebuild. */
    public static String updateUrl() {
        String url = ROOT.get("updateUrl", "");
        return url.isBlank() ? com.ucm.update.UpdateCheck.DEFAULT_URL : url;
    }

    public static void setUpdateUrl(String url) {
        if (url == null || url.isBlank()) ROOT.remove("updateUrl");
        else ROOT.put("updateUrl", url.trim());
    }

    /**
     * The preferences the licence sign-in of versions before 0.7.0 kept: whether to remember the
     * sign-in, whether to sign in at startup, and the account's email address.
     */
    static final List<String> RETIRED_SIGN_IN_KEYS =
            List.of("rememberSignIn", "autoSignIn", "signInEmail");

    /**
     * Where versions before 0.7.0 kept the signed-in session and the licence: {@code
     * ~/.ucm/licence.json}.
     */
    static Path retiredLicenceFile() {
        return Path.of(System.getProperty("user.home"), ".ucm", "licence.json");
    }

    /**
     * Removes what the licence sign-in of versions before 0.7.0 left on this machine: the account's
     * email address and session. UCM has no accounts from 0.7.0, so nothing reads them any more,
     * and an update should not leave someone's address and session behind. Run at every start; once
     * they are gone it finds nothing to do.
     *
     * <p>Only on the real app's preferences: a test or a scripted run has a node of its own, but
     * the file is in the real home folder, and deleting it there would sign an older installed copy
     * out.
     */
    public static void forgetRetiredSignIn() {
        if (Prefs.isDefaultNode()) forgetRetiredSignIn(ROOT, retiredLicenceFile());
    }

    /**
     * {@link #forgetRetiredSignIn()} on a given preferences node and file, so a test can run it on
     * its own.
     */
    public static void forgetRetiredSignIn(Preferences settings, Path licenceFile) {
        for (String key : RETIRED_SIGN_IN_KEYS) settings.remove(key);
        try {
            Files.deleteIfExists(licenceFile);
        } catch (IOException e) {
            // Left for the next start: a file another program holds open cannot be deleted, and
            // nothing reads it.
        }
    }

    /** When the last check ran, so a restart does not mean another request. */
    public static long updateCheckedAt() {
        return ROOT.getLong("updateCheckedAt", 0L);
    }

    public static void setUpdateCheckedAt(long millis) {
        ROOT.putLong("updateCheckedAt", millis);
    }

    /**
     * The version that was running last time the app closed.
     *
     * <p>How "you have just updated" is noticed. Blank on a first install, which is deliberately
     * different from "updated" - somebody opening the app for the first time does not want a list
     * of what changed since a version they never had.
     */
    public static String lastSeenVersion() {
        return ROOT.get("lastSeenVersion", "");
    }

    public static void setLastSeenVersion(String version) {
        ROOT.put("lastSeenVersion", version == null ? "" : version);
    }

    /** A version the user asked not to be told about again. */
    public static String updateSkipped() {
        return ROOT.get("updateSkipped", "");
    }

    public static void setUpdateSkipped(String version) {
        if (version == null || version.isBlank()) ROOT.remove("updateSkipped");
        else ROOT.put("updateSkipped", version);
    }

    // --- previews ------------------------------------------------------------

    /**
     * Whether a preview animates the textures that scroll.
     *
     * <p>22 of this cache's textures move - lava, water, and the fire and infernal capes among them
     * - and showing that costs a repaint every 40ms for as long as one is on screen. On by default
     * because seeing a cape the way the client draws it is the point; off is here for anyone who
     * would rather have the CPU back, and for a still screenshot.
     *
     * <p>Only ever applies to the one item being looked at. Thumbnails and lists stay still
     * whatever this says: a grid of animating icons is a lot of work for something nobody is
     * looking at.
     */
    public static boolean animateTextures() {
        return ROOT.getBoolean("animateTextures", true);
    }

    public static void setAnimateTextures(boolean on) {
        ROOT.putBoolean("animateTextures", on);
    }

    // --- storage -------------------------------------------------------------

    private static File get(String key) {
        String v = ROOT.get(key, "");
        return v.isEmpty() ? null : new File(v);
    }

    private static void put(String key, File f) {
        if (f == null || f.getPath().isEmpty()) ROOT.remove(key);
        else ROOT.put(key, f.getAbsolutePath());
    }

    private static File orCache(File override) {
        return override != null && override.isDirectory() ? override : cache();
    }

    /**
     * Pulls forward whatever the per-editor settings already hold.
     *
     * <p>Run once, so nobody has to re-pick folders they had already chosen. The old values are
     * left where they are rather than deleted - if this turns out to have guessed wrong, nothing
     * has been lost.
     */
    public static void migrateOnce() {
        if (ROOT.getBoolean("migrated", false)) return;
        ROOT.putBoolean("migrated", true);

        if (cache() == null) {
            File itemFolder = Prefs.lastFolder("item-editor");
            if (itemFolder != null) setCache(itemFolder);
        }
        if (interfaces() == null) {
            File dir = Prefs.lastFolder("interface-editor");
            if (dir != null) setInterfaces(dir);
        }
        if (spritesOverride() == null) {
            File dir = Prefs.lastFolder("interface-editor.sprites");
            if (dir != null) setSprites(dir);
        }

        Preferences drops = Prefs.editor("drop-table-editor").node("drops");
        String[] oldKeys = {"eco", "pvp", "custom"};
        for (int i = 0; i < oldKeys.length; i++) {
            if (worldFolder(i) != null) continue;
            String v = drops.get(oldKeys[i], "");
            if (!v.isEmpty()) setWorldFolder(i, new File(v));
        }
        if (dropViewer() == null) {
            String v = drops.get("viewer", "");
            if (!v.isEmpty()) setDropViewer(new File(v));
        }
        if (cache() == null) {
            String v = drops.get("cache", "");
            if (!v.isEmpty()) setCache(new File(v));
        }
    }
}
