package com.ucm.toml;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;

/**
 * One open widget, plus undo and saving.
 *
 * <p>Undo is snapshot based, exactly as {@code captureState()} in state.js: the whole serialized
 * file is pushed before each change. Widgets top out around 120 KB, so this is cheaper than it
 * sounds and immune to the bugs that come with trying to invert individual edits.
 */
public final class EditSession {

    private static final int MAX_UNDO = 100;

    private final File file;
    private final String name;
    private TomlFile doc;
    private final String onDisk;

    private final Deque<String> undo = new ArrayDeque<>();
    private final Deque<String> redo = new ArrayDeque<>();
    private boolean dirty;

    /**
     * The document as it was last written, or as it was opened.
     *
     * <p>Kept so "unsaved" can be a fact rather than a latch. Undoing back to the state you last
     * saved leaves the file exactly as it is on disk, and the editor said otherwise because {@code
     * undo()} simply set the flag.
     *
     * <p>Serialized rather than the bytes read from the file: a file that does not round-trip
     * byte-for-byte would otherwise read as dirty the moment it was opened.
     */
    private String saved;

    /**
     * What we believe is in the target file, or null when we have never read or written it.
     *
     * <p>Null is the interesting case: this session reads one file and writes another - a stock
     * widget whose edits belong in the patch layer - and the target may already hold a patch nobody
     * here has looked at. See {@link #wouldReplace()}.
     */
    private String targetSeen;

    /** Where a save goes, which is not always where the read came from. */
    private final File target;

    private EditSession(File file, File target, String name, String text) {
        this.file = file;
        this.target = target;
        this.name = name;
        this.onDisk = text;
        this.doc = TomlFile.parse(text);
        this.saved = doc.serialize();
        this.targetSeen = target.equals(file) ? text : null;
    }

    public static EditSession open(File file) throws IOException {
        return open(file, file);
    }

    /**
     * Reads one file and saves to another.
     *
     * <p>A layered cache resolves a widget to whichever layer last defines it, and that is often
     * the stock one. Editing it must not write there, so the read and the write are separate: the
     * content comes from the winning layer, the save lands in the patch layer.
     */
    public static EditSession open(File source, File target) throws IOException {
        String text = new String(Files.readAllBytes(source.toPath()), StandardCharsets.UTF_8);
        return new EditSession(source, target, source.getName(), text);
    }

    /** Where this session will write. */
    public File target() {
        return target;
    }

    /** Where it was read from - the same file only when it is not a copy-on-write. */
    public File source() {
        return file;
    }

    public TomlFile doc() {
        return doc;
    }

    public String name() {
        return name;
    }

    public boolean dirty() {
        return dirty;
    }

    public boolean canUndo() {
        return !undo.isEmpty();
    }

    public boolean canRedo() {
        return !redo.isEmpty();
    }

    /** True when the file parsed and re-serialized byte-for-byte. */
    public boolean roundTrips() {
        return doc.serialize().equals(onDisk);
    }

    public List<CompInfo> comps() {
        return Layout.comps(doc);
    }

    public Map<Integer, CompInfo> byId() {
        return Layout.byId(comps());
    }

    // --- undo --------------------------------------------------------------

    /**
     * Push the current state. Call once before a change, not per mutation.
     *
     * <p>A snapshot identical to the one already on top is not recorded. Half the gestures in the
     * editor snapshot before they know whether they will change anything - a field committing on
     * focus-loss, a drag that ends where it began, a colour re-picked - and each of those left an
     * entry behind that undid to the state it was already in. One action then took three or four
     * presses to undo, which is the complaint this fixes.
     */
    public void snapshot() {
        String now = doc.serialize();
        if (now.equals(undo.peek())) {
            return; // nothing has moved since the last one
        }
        undo.push(now);
        while (undo.size() > MAX_UNDO) undo.removeLast();
        redo.clear();
    }

    /**
     * Back one step, and always a step that shows.
     *
     * <p>Entries equal to the current state are dropped rather than applied: the last gesture
     * before them changed nothing, so restoring them would spend a press redrawing the same
     * document.
     */
    public void undo() {
        String now = doc.serialize();
        while (!undo.isEmpty() && undo.peek().equals(now)) {
            undo.pop();
        }
        if (undo.isEmpty()) return;
        redo.push(now);
        doc = TomlFile.parse(undo.pop());
        dirty = !doc.serialize().equals(saved);
    }

    public void redo() {
        if (redo.isEmpty()) return;
        undo.push(doc.serialize());
        doc = TomlFile.parse(redo.pop());
        dirty = !doc.serialize().equals(saved);
    }

    public void markDirty() {
        dirty = true;
    }

    // --- edits -------------------------------------------------------------

    /** Outcome of an attempted write. */
    public enum Result {
        /** The file changed. */
        CHANGED,
        /** The section exists and already held this value. */
        UNCHANGED,
        /** No such component, or no such section within it. */
        MISSING
    }

    /** True when the component has the given sub-section, e.g. ".cs2.Text". */
    public boolean hasSection(int id, String suffix) {
        TomlFile.Block b = doc.block(id);
        return b != null && TomlFile.hasSection(b.text, id, suffix);
    }

    /**
     * Surgical value replacement.
     *
     * <p>Distinguishing UNCHANGED from MISSING matters: a field committing on focus-loss re-writes
     * its current value constantly, and treating that as a failure produced a spurious "no such
     * section" warning and a junk undo entry every time you tabbed away.
     */
    public Result set(int id, String suffix, String key, String rawValue) {
        TomlFile.Block b = doc.block(id);
        if (b == null || !TomlFile.hasSection(b.text, id, suffix)) return Result.MISSING;
        String before = b.text;
        b.text = TomlFile.setRaw(b.text, id, suffix, key, rawValue);
        if (b.text.equals(before)) return Result.UNCHANGED;
        dirty = true;
        return Result.CHANGED;
    }

    /** Takes a key's line out of a section; UNCHANGED when it was not there. */
    public Result remove(int id, String suffix, String key) {
        TomlFile.Block b = doc.block(id);
        if (b == null || !TomlFile.hasSection(b.text, id, suffix)) return Result.MISSING;
        String before = b.text;
        b.text = TomlFile.removeRaw(b.text, id, suffix, key);
        if (b.text.equals(before)) return Result.UNCHANGED;
        dirty = true;
        return Result.CHANGED;
    }

    /** Convenience for the common case: did anything actually change? */
    public boolean changed(int id, String suffix, String key, String rawValue) {
        return set(id, suffix, key, rawValue) == Result.CHANGED;
    }

    /** Geometry lives directly under [id], which every component has. */
    public boolean setInt(int id, String key, int value) {
        return set(id, "", key, String.valueOf(value)) == Result.CHANGED;
    }

    /** Reads a value back exactly as it is written in the file, or null. */
    public String raw(int id, String suffix, String key) {
        TomlFile.Block b = doc.block(id);
        return b == null ? null : TomlFile.getRaw(b.text, id, suffix, key);
    }

    /** Reads a component's current geometry straight from the file. */
    public Integer geom(int id, String key) {
        TomlFile.Block b = doc.block(id);
        return b == null ? null : TomlFile.getInt(b.text, id, "", key);
    }

    // --- saving ------------------------------------------------------------

    /**
     * Writes the file back.
     *
     * <p>Note this does <em>not</em> renumber into tree order the way the browser editor does on
     * save — {@code renumberCanonical} is not ported yet. That only matters for widgets that were
     * already jumbled before the editor touched them; ordinary editing here never reorders ids, so
     * nothing silently shifts under wired server handlers.
     */
    public void save() throws IOException {
        saveTo(target);
    }

    /**
     * Writes to an arbitrary file - what "Save as" needs. The session keeps pointing at its
     * original target, so the caller decides whether to follow the copy or stay on the file that
     * was open.
     */
    public void saveTo(File where) throws IOException {
        File parent = where.getParentFile();
        if (parent != null && !parent.isDirectory()) parent.mkdirs();
        String text = doc.serialize();
        Files.write(where.toPath(), text.getBytes(StandardCharsets.UTF_8));
        if (where.equals(target)) {
            saved = text;
            targetSeen = text;
            dirty = false;
        }
    }

    /**
     * True when the file on disk is no longer what was read at open time - someone else, or another
     * tool, has written it since. Saving would throw their change away, so the UI asks first.
     *
     * <p>A missing file counts as unchanged: writing it back is creating it, not overwriting
     * anything.
     */
    public boolean changedOnDisk() {
        try {
            // Never read or written by us, so there is nothing it could have
            // changed from. A target that exists in that state is a different
            // file we are about to replace, which wouldReplace() reports and
            // this must not claim as an edit made behind our back.
            if (targetSeen == null || !target.isFile()) return false;
            return !Files.readString(target.toPath()).equals(targetSeen);
        } catch (IOException e) {
            return false; // unreadable: let the save attempt report it
        }
    }

    /**
     * True when saving would replace a file this session has never touched.
     *
     * <p>The copy-on-write case: a stock widget was opened from {@code 0_jagex} and its edits
     * belong in the patch layer, but a patch for it is already sitting there. Writing would throw
     * that patch away, and it is not the file on screen, so nothing about the editor hints at what
     * is being lost.
     */
    public boolean wouldReplace() {
        return targetSeen == null && target.isFile();
    }

    // --- helpers shared with the UI ---------------------------------------

    /**
     * Converts a wanted on-screen offset back into the raw value for an alignment mode. Ported from
     * {@code rawFor()} in props.js; Ths modes are approximated as Min, as they are there.
     */
    public static int rawFor(String mode, int target, int parentSize, int size) {
        if ("Center".equals(mode)) return target - (int) Math.round((parentSize - size) / 2.0);
        if ("Max".equals(mode)) return parentSize - size - target;
        return target;
    }
}
