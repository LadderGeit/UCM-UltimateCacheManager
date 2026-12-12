package com.ucm.toml;

import com.ucm.FileNames;
import com.ucm.cache.MapFormat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Ground items, read from the server's {@code data/items/spawns/**.json}.
 *
 * <p>The same shape as {@link NpcSpawns} and for the same reason: these files are hand-written,
 * carry {@code //} comments naming what each id is, and a round trip through a JSON writer would
 * reformat every one of them - turning one added item into a diff nobody can review. So the file
 * text is kept and edited in place, and only the entry being changed is rewritten.
 *
 * <p>Recursive, like the server's loader: {@code data/items/spawns} has a {@code dungeons} folder
 * under it that a single-level listing would miss.
 */
public final class ItemSpawns {

    /** One placed item, in world coordinates. */
    public static final class Spawn {
        public final int id;
        public final int x;
        public final int y;
        public final int z;
        public final Path file;

        /** Where this entry's braces sit in the file, for editing it in place. */
        int entryFrom = -1;

        int entryTo = -1;

        Spawn(int id, int x, int y, int z, Path file) {
            this.id = id;
            this.x = x;
            this.y = y;
            this.z = z;
            this.file = file;
        }

        public String fileName() {
            return file == null ? "?" : file.getFileName().toString();
        }

        /**
         * Whether two reads describe the same placed item.
         *
         * <p>Not {@code ==}: every edit to a file reparses it and replaces the Spawn objects that
         * came from it, so anything holding one from before the edit - a selection, a drag - is
         * holding an entry that is no longer in the list and whose offsets point into text that has
         * moved.
         */
        public boolean sameAs(Spawn o) {
            return o != null
                    && o.id == id
                    && o.x == x
                    && o.y == y
                    && o.z == z
                    && java.util.Objects.equals(file, o.file);
        }
    }

    private static final Pattern ENTRY =
            Pattern.compile("\\{[^{}]*?\"id\"\\s*:\\s*\"?(\\d+)\"?[^{}]*?\\}", Pattern.DOTALL);
    private static final Pattern FIELD = Pattern.compile("\"([xyz])\"\\s*:\\s*\"?(-?\\d+)\"?");

    private final List<Spawn> spawns = new ArrayList<>();
    private final Map<Path, String> sources = new LinkedHashMap<>();
    private final java.util.Set<Path> dirty = new LinkedHashSet<>();
    private int version;

    public static ItemSpawns load(Path dir) {
        ItemSpawns loaded = new ItemSpawns();
        if (dir == null || !Files.isDirectory(dir)) {
            return loaded;
        }
        try (var walk = Files.walk(dir)) {
            walk.filter(Files::isRegularFile)
                    .filter(f -> f.getFileName().toString().endsWith(".json"))
                    .sorted()
                    .forEach(loaded::readFile);
        } catch (Exception ignored) {
            // Nothing readable: no ground items to show.
        }
        return loaded;
    }

    private void readFile(Path file) {
        try {
            sources.put(file, Files.readString(file, StandardCharsets.UTF_8));
        } catch (Exception ex) {
            return;
        }
        parse(file);
    }

    /** Reads one file's entries, replacing whatever was read from it before. */
    private void parse(Path file) {
        version++;
        spawns.removeIf(s -> file.equals(s.file));
        String text = sources.get(file);
        if (text == null) {
            return;
        }
        Matcher m = ENTRY.matcher(text);
        while (m.find()) {
            int id = Integer.parseInt(m.group(1));
            int x = Integer.MIN_VALUE;
            int y = Integer.MIN_VALUE;
            int z = 0;
            Matcher f = FIELD.matcher(m.group());
            while (f.find()) {
                int v = Integer.parseInt(f.group(2));
                switch (f.group(1)) {
                    case "x" -> x = v;
                    case "y" -> y = v;
                    default -> z = v;
                }
            }
            if (x == Integer.MIN_VALUE || y == Integer.MIN_VALUE) {
                continue;
            }
            Spawn sp = new Spawn(id, x, y, z, file);
            sp.entryFrom = m.start();
            sp.entryTo = m.end();
            spawns.add(sp);
        }
    }

    public List<Spawn> all() {
        return spawns;
    }

    /** Those standing inside one region, on one plane. */
    public List<Spawn> inRegion(int baseX, int baseY, int plane) {
        List<Spawn> out = new ArrayList<>();
        for (Spawn sp : spawns) {
            if (sp.z == plane
                    && sp.x >= baseX
                    && sp.x < baseX + MapFormat.REGION_TILES
                    && sp.y >= baseY
                    && sp.y < baseY + MapFormat.REGION_TILES) {
                out.add(sp);
            }
        }
        return out;
    }

    /**
     * The entry now standing where one read earlier stood, or null if it is gone.
     *
     * <p>What anything holding a {@link Spawn} across an edit has to go through - see {@link
     * Spawn#sameAs}. Removing an item by a stale Spawn would splice at offsets belonging to the
     * text as it was, which is a cut in the wrong place rather than a no-op.
     */
    public Spawn live(Spawn like) {
        if (like == null) {
            return null;
        }
        for (Spawn sp : spawns) {
            if (sp == like || sp.sameAs(like)) {
                return sp;
            }
        }
        return null;
    }

    /**
     * Moves one item to another tile, rewriting the numbers in its own entry.
     *
     * <p>Not remove-then-add: these files are hand-maintained, an entry carries a trailing {@code
     * // snape grass} naming what it is, and a re-add would both strand that comment on the entry
     * above and write the item into the region-named file rather than the one somebody kept it in.
     *
     * @return the entry as it reads after the move - the file is reparsed, so the Spawn passed in
     *     is not the one in the list any more - or null when there was nothing to move
     */
    public Spawn moveTo(Spawn spawn, int x, int y) {
        Spawn at = live(spawn);
        if (at == null) {
            return null;
        }
        if (at.x == x && at.y == y) {
            return at;
        }
        String text = sources.get(at.file);
        if (text == null || at.entryFrom < 0) {
            return null;
        }
        String entry = text.substring(at.entryFrom, at.entryTo);
        List<int[]> numbers = new ArrayList<>();
        Matcher f = FIELD.matcher(entry);
        while (f.find()) {
            char which = f.group(1).charAt(0);
            if (which == 'x' || which == 'y') {
                numbers.add(new int[] {f.start(2), f.end(2), which});
            }
        }
        // Right to left, so replacing one number does not move the next one.
        numbers.sort((a, b) -> Integer.compare(b[0], a[0]));
        StringBuilder edited = new StringBuilder(entry);
        for (int[] n : numbers) {
            edited.replace(n[0], n[1], String.valueOf(n[2] == 'x' ? x : y));
        }
        sources.put(at.file, text.substring(0, at.entryFrom) + edited + text.substring(at.entryTo));
        dirty.add(at.file);
        parse(at.file);
        for (Spawn sp : spawns) {
            if (at.file.equals(sp.file)
                    && sp.id == at.id
                    && sp.x == x
                    && sp.y == y
                    && sp.z == at.z) {
                return sp;
            }
        }
        return null;
    }

    /** The file a new item in this region belongs in, region-named as npcs are. */
    public Path fileFor(Path dir, int baseX, int baseY) {
        return dir.resolve(
                (baseX / MapFormat.REGION_TILES)
                        + "_"
                        + (baseY / MapFormat.REGION_TILES)
                        + FileNames.JSON);
    }

    /**
     * Writes one item into a file's array, creating the file's text if new.
     *
     * @return the spawn as it was parsed back, or null if the text was unusable
     */
    public Spawn add(Path file, int id, int x, int y, int z) {
        String text = sources.get(file);
        if (text == null) {
            text = "[\n]\n";
        }
        int close = text.lastIndexOf(']');
        if (close < 0) {
            return null;
        }
        int open = text.lastIndexOf('[', close);
        boolean empty = true;
        for (int i = open + 1; i < close; i++) {
            if (!Character.isWhitespace(text.charAt(i))) {
                empty = false;
                break;
            }
        }
        String entry = "{\"id\": " + id + ", \"x\": " + x + ", \"y\": " + y + ", \"z\": " + z + "}";
        String built;
        if (empty) {
            built = text.substring(0, close) + "  " + entry + "\n" + text.substring(close);
        } else {
            int prev = text.lastIndexOf('}', close);
            if (prev < 0) {
                return null;
            }
            // The comma belongs against the brace, but the new entry belongs
            // after whatever else is on that line. These files label entries
            // with a trailing "// snape grass", and splicing between the brace
            // and the comment moved the comment onto the new item - so the file
            // still parsed and every comment in it now named the wrong thing.
            int lineEnd = text.indexOf('\n', prev);
            if (lineEnd < 0 || lineEnd > close) {
                lineEnd = prev + 1;
            }
            built =
                    text.substring(0, prev + 1)
                            + ","
                            + text.substring(prev + 1, lineEnd)
                            + "\n  "
                            + entry
                            + text.substring(lineEnd);
        }
        sources.put(file, built);
        dirty.add(file);
        parse(file);
        for (Spawn sp : spawns) {
            if (file.equals(sp.file) && sp.id == id && sp.x == x && sp.y == y && sp.z == z) {
                return sp;
            }
        }
        return null;
    }

    /** Cuts one entry out, taking a comma on whichever side has one. */
    public void remove(Spawn wanted) {
        // Through the live entry, never the one handed in: a caller holding a
        // Spawn from before some other edit would otherwise cut at offsets that
        // belong to text which has since moved.
        Spawn spawn = live(wanted);
        if (spawn == null || spawn.entryFrom < 0) {
            return;
        }
        String text = sources.get(spawn.file);
        if (text == null) {
            return;
        }
        int from = spawn.entryFrom;
        int to = spawn.entryTo;
        int after = to;
        while (after < text.length() && Character.isWhitespace(text.charAt(after))) {
            after++;
        }
        if (after < text.length() && text.charAt(after) == ',') {
            to = after + 1;
        }
        // Back to the start of its own line, so removing an entry does not
        // leave the indentation behind as a line of spaces.
        while (from > 0 && (text.charAt(from - 1) == ' ' || text.charAt(from - 1) == '\t')) {
            from--;
        }
        if (from > 0
                && text.charAt(from - 1) == '\n'
                && to < text.length()
                && text.charAt(to) == '\n') {
            to++;
        }
        sources.put(
                spawn.file,
                dropDanglingComma(new StringBuilder(text).replace(from, to, "").toString()));
        dirty.add(spawn.file);
        parse(spawn.file);
    }

    /**
     * Removes a comma left with nothing after it before the closing bracket.
     *
     * <p>Taking the last entry out leaves the previous one's comma dangling. Skipping backwards
     * over whitespace does not find it, because these files label entries with a trailing {@code //
     * snape grass} and the scan walks into the comment - so the comma is found by looking forward
     * from the last brace instead, and only removed when nothing but space and comments stands
     * between it and the bracket.
     */
    private static String dropDanglingComma(String text) {
        int close = text.lastIndexOf(']');
        int brace = close < 0 ? -1 : text.lastIndexOf('}', close);
        if (brace < 0) {
            return text;
        }
        int comma = text.indexOf(',', brace);
        if (comma < 0 || comma > close) {
            return text;
        }
        boolean inComment = false;
        for (int i = comma + 1; i < close; i++) {
            char c = text.charAt(i);
            if (inComment) {
                if (c == '\n') {
                    inComment = false;
                }
                continue;
            }
            if (c == '/' && i + 1 < close && text.charAt(i + 1) == '/') {
                inComment = true;
                i++;
                continue;
            }
            if (!Character.isWhitespace(c)) {
                return text; // a real entry follows; the comma is doing its job
            }
        }
        return new StringBuilder(text).deleteCharAt(comma).toString();
    }

    public void save() throws IOException {
        for (Path file : new ArrayList<>(dirty)) {
            String text = sources.get(file);
            if (text != null) {
                Files.createDirectories(file.getParent());
                Files.writeString(file, text, StandardCharsets.UTF_8);
            }
        }
        dirty.clear();
    }

    public boolean isDirty() {
        return !dirty.isEmpty();
    }

    public int dirtyFileCount() {
        return dirty.size();
    }

    public int version() {
        return version;
    }

    public int count() {
        return spawns.size();
    }

    /** The text of every file, for undo. */
    public Map<Path, String> snapshot() {
        return new LinkedHashMap<>(sources);
    }

    /** Replaces everything with a snapshot, reparsing from it. */
    public void restore(Map<Path, String> snap) {
        spawns.clear();
        sources.clear();
        sources.putAll(snap);
        for (Path p : new ArrayList<>(sources.keySet())) {
            parse(p);
        }
        version++;
    }
}
