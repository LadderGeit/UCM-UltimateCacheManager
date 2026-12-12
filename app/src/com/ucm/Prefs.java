package com.ucm;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.prefs.Preferences;

/**
 * Persistent settings, backed by java.util.prefs so there is no file format to maintain and no
 * dependency to add.
 *
 * <p>Keys are namespaced per editor - "ucm.interface-editor.*" and friends - the same convention
 * the browser editors already use in localStorage, so the two stay conceptually aligned while we
 * migrate.
 */
public final class Prefs {
    /**
     * The node the installed app keeps its preferences in; tests and scripted runs name another.
     */
    static final String DEFAULT_NODE = "ucm";

    /**
     * The preferences node everything is stored under. {@code ucm}, unless {@code -Ducm.prefs.node}
     * says otherwise - which a scripted test run of the desktop shell does, so pressing Save in a
     * test cannot rewrite the folders somebody actually works with.
     */
    static final String NODE = System.getProperty("ucm.prefs.node", DEFAULT_NODE);

    private static final Preferences ROOT = Preferences.userRoot().node(NODE);
    private static final int MAX_RECENT = 8;

    private Prefs() {}

    /**
     * Whether this run keeps the real app's preferences, rather than a test's or a scripted run's
     * own.
     */
    static boolean isDefaultNode() {
        return DEFAULT_NODE.equals(NODE);
    }

    public static Preferences editor(String editorId) {
        return ROOT.node(editorId);
    }

    /**
     * What the usage count remembers: the last day it was counted, and that it ever was. See
     * UsageCount.
     */
    public static Preferences usage() {
        return ROOT.node("usage");
    }

    // --- window geometry ---------------------------------------------------

    public static void saveWindow(int x, int y, int w, int h, boolean maximized) {
        Preferences p = ROOT.node("window");
        p.putInt("x", x);
        p.putInt("y", y);
        p.putInt("w", w);
        p.putInt("h", h);
        p.putBoolean("max", maximized);
    }

    public static int[] windowBounds(int defW, int defH) {
        Preferences p = ROOT.node("window");
        return new int[] {
            p.getInt("x", Integer.MIN_VALUE),
            p.getInt("y", Integer.MIN_VALUE),
            p.getInt("w", defW),
            p.getInt("h", defH)
        };
    }

    public static boolean windowMaximized() {
        return ROOT.node("window").getBoolean("max", false);
    }

    // --- recent folders, per editor ----------------------------------------

    /** Most-recent-first list of folders that still exist on disk. */
    public static List<File> recentFolders(String editorId) {
        Preferences p = editor(editorId).node("recent");
        List<File> out = new ArrayList<>();
        for (int i = 0; i < MAX_RECENT; i++) {
            String s = p.get("f" + i, null);
            if (s == null || s.isEmpty()) continue;
            File f = new File(s);
            if (f.isDirectory()) out.add(f);
        }
        return out;
    }

    /** Pushes a folder to the front, de-duplicating and trimming to MAX_RECENT. */
    public static void pushRecentFolder(String editorId, File folder) {
        if (folder == null) return;
        List<File> list = recentFolders(editorId);
        list.removeIf(f -> f.getAbsolutePath().equalsIgnoreCase(folder.getAbsolutePath()));
        list.add(0, folder);
        while (list.size() > MAX_RECENT) list.remove(list.size() - 1);

        Preferences p = editor(editorId).node("recent");
        for (int i = 0; i < MAX_RECENT; i++) {
            if (i < list.size()) p.put("f" + i, list.get(i).getAbsolutePath());
            else p.remove("f" + i);
        }
    }

    public static File lastFolder(String editorId) {
        List<File> r = recentFolders(editorId);
        return r.isEmpty() ? null : r.get(0);
    }

    /**
     * Forgets every remembered divider position, for the Settings dialog's reset. Recent folders
     * and the window's own bounds are left alone: a layout you cannot see the edges of any more is
     * the thing worth undoing, not the list of places you have opened.
     */
    public static void clearLayouts() {
        try {
            for (String editor : ROOT.childrenNames()) {
                Preferences p = ROOT.node(editor);
                if (p.nodeExists("splits")) p.node("splits").removeNode();
            }
            ROOT.flush();
        } catch (java.util.prefs.BackingStoreException ignored) {
            // Nothing to forget, or the store is unavailable - either way the
            // user's next drag writes a fresh value anyway.
        }
    }

    public static void clearRecent(String editorId) {
        Preferences p = editor(editorId).node("recent");
        for (int i = 0; i < MAX_RECENT; i++) p.remove("f" + i);
    }
}
