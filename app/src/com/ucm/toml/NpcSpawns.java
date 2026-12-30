package com.ucm.toml;

import com.ucm.GameUnits;
import com.ucm.cache.MapFormat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Where npcs are placed, read from the server's {@code data/npcs/spawns/*.json}.
 *
 * <p>Spawns are not in the cache - they are the server's own data - so a map showing only cache
 * contents is missing every shopkeeper, banker and guard. That is most of what makes a region
 * recognisable.
 *
 * <p>Parsed with a regex rather than a JSON library: the files carry comments and trailing commas
 * that strict parsers reject, and this only needs five fields. Anything it cannot read is skipped
 * rather than failing the load.
 *
 * <p>Moving a spawn rewrites the two numbers in place rather than re-serialising the file. These
 * are hand-maintained files with their own ordering, spacing and comments, and a round trip through
 * a JSON writer would reformat all of it - turning a one-tile move into a diff nobody can review.
 */
public final class NpcSpawns {

    private static final Pattern NAME =
            Pattern.compile("\"(?:npcName|name)\"\\s*:\\s*\"([^\"]*)\"");

    /**
     * The numbers are optionally quoted, because both styles are in the folder: Ardougne.json
     * writes {@code "id": 8849} and SorceresssGarden.json writes {@code "id": "1805"}. Requiring
     * bare digits silently dropped every file of the second kind - 79 of 142, about three quarters
     * of all spawns.
     *
     * <p>The quotes sit outside the capturing group on purpose: the spans taken from it are what a
     * move rewrites, and they have to land on the digits.
     */
    private static final Pattern ENTRY =
            Pattern.compile(
                    "\"id\"\\s*:\\s*\"?(?<id>\\d+)\"?"
                            + "|\"x\"\\s*:\\s*\"?(?<x>\\d+)\"?"
                            + "|\"y\"\\s*:\\s*\"?(?<y>\\d+)\"?"
                            + "|\"z\"\\s*:\\s*\"?(?<z>\\d+)\"?"
                            + "|\"(?:npcName|name)\"\\s*:\\s*\"(?<name>[^\"]*)\"");

    /** One placed npc, in world coordinates. */
    public static final class Spawn {
        public final int id;
        public int x;
        public int y;
        public final int z;
        public String name;

        /** Which file it came from, and where its numbers sit inside it. */
        final Path file;

        final int xFrom, xTo, yFrom, yTo;

        /** The whole {@code { ... }} block, for removing or copying it. */
        int entryFrom = -1, entryTo = -1;

        Spawn(
                int id,
                int x,
                int y,
                int z,
                String name,
                Path file,
                int xFrom,
                int xTo,
                int yFrom,
                int yTo) {
            this.id = id;
            this.x = x;
            this.y = y;
            this.z = z;
            this.name = name;
            this.file = file;
            this.xFrom = xFrom;
            this.xTo = xTo;
            this.yFrom = yFrom;
            this.yTo = yTo;
        }

        /** True once this file can no longer be spliced safely. */
        boolean placed() {
            return file != null && xFrom >= 0 && yFrom >= 0;
        }

        public String fileName() {
            return file == null ? "?" : file.getFileName().toString();
        }
    }

    private final List<Spawn> spawns = new ArrayList<>();
    private final List<String> files = new ArrayList<>();

    /** See {@link #version()}. */
    private int version;

    private final Map<Path, String> sources = new LinkedHashMap<>();
    private final java.util.Set<Path> dirty = new java.util.LinkedHashSet<>();

    /**
     * For spawns kept somewhere else: why {@link #save} is not how they are written; null
     * otherwise.
     */
    private String elsewhere;

    /**
     * Spawns from texts in this class's file format, by a name for each, edited here in memory and
     * written back by their owner, not by {@link #save}, which refuses with [why]. A packed cache's
     * server keeps its npcs in its own files (com.ucm.packed.ServerSpawns).
     */
    public static NpcSpawns inMemory(Map<Path, String> texts, String why) {
        NpcSpawns out = new NpcSpawns();
        for (Map.Entry<Path, String> e : texts.entrySet()) out.parse(e.getKey(), e.getValue());
        out.elsewhere = why;
        return out;
    }

    private void refuseIfReadOnly() {
        if (elsewhere != null) throw new IllegalStateException(elsewhere);
    }

    /**
     * Reads every spawn file under the directory; an absent directory is empty.
     *
     * <p>Recursive, because the server's loader is: {@code npc_spawns} declares {@code
     * npcs/spawns/*.json} and {@code DataFile.load} walks it. Listing only the top level left
     * {@code spawns/dungeons/} invisible here while the game spawned all of it - 50 files,
     * including the rev caves.
     */
    public static NpcSpawns load(Path dir) {
        NpcSpawns loaded = new NpcSpawns();
        if (dir == null || !Files.isDirectory(dir)) {
            return loaded;
        }
        try (var listing = Files.walk(dir)) {
            listing.filter(f -> f.getFileName().toString().endsWith(".json"))
                    .filter(Files::isRegularFile)
                    .sorted()
                    .forEach(loaded::readFile);
        } catch (Exception ignored) {
            // Nothing readable: the layer simply shows nothing.
        }
        return loaded;
    }

    private void readFile(Path file) {
        String text;
        try {
            text = Files.readString(file, StandardCharsets.UTF_8);
        } catch (Exception ex) {
            return;
        }
        parse(file, text);
    }

    /** Parses one file's text into spawns, replacing anything read from it. */
    private void parse(Path file, String text) {
        version++;
        if (!files.contains(file.getFileName().toString())) {
            files.add(file.getFileName().toString());
        }
        sources.put(file, text);

        // Fields arrive in order within an entry; an entry is complete once a
        // second "id" appears or the text ends.
        int id = -1, x = -1, y = -1, z = 0;
        int xFrom = -1, xTo = -1, yFrom = -1, yTo = -1;
        String name = "";
        Matcher m = ENTRY.matcher(text);
        while (m.find()) {
            if (m.group("id") != null) {
                if (id >= 0 && x >= 0 && y >= 0) {
                    spawns.add(new Spawn(id, x, y, z, name, file, xFrom, xTo, yFrom, yTo));
                }
                id = Integer.parseInt(m.group("id"));
                x = y = -1;
                xFrom = xTo = yFrom = yTo = -1;
                z = 0;
                name = "";
            } else if (m.group("x") != null) {
                x = Integer.parseInt(m.group("x"));
                xFrom = m.start("x");
                xTo = m.end("x");
            } else if (m.group("y") != null) {
                y = Integer.parseInt(m.group("y"));
                yFrom = m.start("y");
                yTo = m.end("y");
            } else if (m.group("z") != null) {
                z = Integer.parseInt(m.group("z"));
            } else if (m.group("name") != null) {
                name = m.group("name");
            }
        }
        if (id >= 0 && x >= 0 && y >= 0) {
            spawns.add(new Spawn(id, x, y, z, name, file, xFrom, xTo, yFrom, yTo));
        }
        for (Spawn sp : spawns) {
            if (file.equals(sp.file) && sp.entryFrom < 0) {
                markEntry(sp, text);
            }
        }
    }

    /**
     * Finds the object braces around a spawn.
     *
     * <p>Walks out from a field this entry certainly has rather than trying to tokenise the file:
     * these are hand-edited and carry comments and trailing commas that a real parser rejects,
     * which is why the reader is a regex in the first place.
     */
    private static void markEntry(Spawn sp, String text) {
        int anchor = sp.xFrom;
        if (anchor < 0) {
            return;
        }
        int open = text.lastIndexOf('{', anchor);
        if (open < 0) {
            return;
        }
        int depth = 0;
        for (int i = open; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '{') {
                depth++;
            } else if (c == '}') {
                if (--depth == 0) {
                    sp.entryFrom = open;
                    sp.entryTo = i + 1;
                    // The name may sit before or after the id, so read it back
                    // from the braces rather than trust the parse order.
                    Matcher nm = NAME.matcher(text.substring(sp.entryFrom, sp.entryTo));
                    if (nm.find()) {
                        sp.name = nm.group(1);
                    }
                    return;
                }
            }
        }
    }

    /**
     * Which way a compass letter faces, in the client's angle units.
     *
     * <p>Copied from the server's {@code io.ruin.model.map.Direction}, which is what actually reads
     * these files: south is 0 and the rest run clockwise in steps of 256. Worth copying rather than
     * deriving, because the derivation anyone would reach for - north is zero, clockwise - is wrong
     * at both ends and still yields npcs facing a perfectly plausible wrong way.
     *
     * <p>An unknown or missing letter faces south, as the server does.
     */
    public static int facing(String cardinal) {
        int point = cardinal == null ? -1 : COMPASS.indexOf(cardinal.trim().toUpperCase());
        return point < 0 ? 0 : point * GameUnits.FULL_TURN / COMPASS.size();
    }

    /** The compass points in the order the client's angle turns through them, south first at 0. */
    private static final List<String> COMPASS = List.of("S", "SW", "W", "NW", "N", "NE", "E", "SE");

    public List<Spawn> all() {
        return spawns;
    }

    /** Spawns inside one region and plane, in local tile coordinates. */
    public List<Spawn> inRegion(int baseX, int baseY, int plane) {
        List<Spawn> hits = new ArrayList<>();
        for (Spawn s : spawns) {
            if (s.z == plane
                    && s.x >= baseX
                    && s.x < baseX + MapFormat.REGION_TILES
                    && s.y >= baseY
                    && s.y < baseY + MapFormat.REGION_TILES) {
                hits.add(s);
            }
        }
        return hits;
    }

    /** Moves one spawn. Returns false when its file cannot be rewritten. */
    public boolean moveTo(Spawn spawn, int x, int y) {
        if (!spawn.placed()) {
            return false;
        }
        if (spawn.x == x && spawn.y == y) {
            return true;
        }
        spawn.x = x;
        spawn.y = y;
        dirty.add(spawn.file);
        version++;
        return true;
    }

    /**
     * Applies any pending moves to the stored text.
     *
     * <p>A drag only changes the numbers on the Spawn; the text catches up here. Structural edits
     * below have to call this first, because they reparse the file and would otherwise throw those
     * moves away.
     */
    private void flushMoves() {
        for (Path file : new ArrayList<>(dirty)) {
            String text = withMoves(file);
            if (text != null) {
                sources.put(file, text);
            }
        }
    }

    /**
     * A file's text with its pending moves in it, without storing it.
     *
     * <p>Read-only on purpose: the offsets on every Spawn describe the stored text, so writing
     * moves into it is only safe just before a reparse, which is what flushMoves' callers do.
     */
    private String withMoves(Path file) {
        String text = sources.get(file);
        if (text == null || !dirty.contains(file)) {
            return text;
        }
        // One pass, front to back, copying the text once. It used to splice each
        // spawn's numbers into a StringBuilder from the end, and every replace
        // copied the rest of the text: harmless for a spawn file of a few hundred
        // entries, 1.3 seconds for a packed cache's server with 25,691 in one text
        // (ServerSpawns), paid on every snapshot, which every edit takes.
        List<Spawn> here = new ArrayList<>();
        for (Spawn s : spawns) {
            if (file.equals(s.file) && s.placed()) {
                here.add(s);
            }
        }
        here.sort(
                (a, b) -> Integer.compare(Math.min(a.xFrom, a.yFrom), Math.min(b.xFrom, b.yFrom)));
        StringBuilder sb = new StringBuilder(text.length());
        int at = 0;
        for (Spawn s : here) {
            boolean xFirst = s.xFrom < s.yFrom;
            int aFrom = xFirst ? s.xFrom : s.yFrom, aTo = xFirst ? s.xTo : s.yTo;
            int bFrom = xFirst ? s.yFrom : s.xFrom, bTo = xFirst ? s.yTo : s.xTo;
            if (aFrom < at) {
                continue; // overlapping fields cannot happen in a parsed file; never write over
                // text already copied
            }
            sb.append(text, at, aFrom).append(xFirst ? s.x : s.y);
            sb.append(text, aTo, bFrom).append(xFirst ? s.y : s.x);
            at = bTo;
        }
        return sb.append(text, at, text.length()).toString();
    }

    /** Re-reads one file's text, replacing the spawns that came from it. */
    private void reparseOne(Path file) {
        String text = sources.get(file);
        if (text == null) {
            return;
        }
        spawns.removeIf(sp -> file.equals(sp.file));
        parse(file, text);
    }

    /**
     * Rewrites one entry's text and reparses the file.
     *
     * <p>Structural edits shift every offset after them, so rather than trying to patch each one up
     * the file is simply read again. It is a few hundred lines; correctness is worth more than the
     * microseconds.
     *
     * @return the same spawn as it now exists, or null if it went away
     */
    private Spawn spliceEntry(Spawn spawn, int from, int to, String replacement) {
        if (spawn.entryFrom < 0 || spawn.file == null) {
            return spawn;
        }
        flushMoves();
        String text = sources.get(spawn.file);
        if (text == null) {
            return spawn;
        }
        int id = spawn.id;
        int keepX = spawn.x;
        int keepY = spawn.y;
        sources.put(spawn.file, new StringBuilder(text).replace(from, to, replacement).toString());
        dirty.add(spawn.file);
        Path file = spawn.file;
        reparseOne(file);
        for (Spawn sp : spawns) {
            if (file.equals(sp.file) && sp.id == id && sp.x == keepX && sp.y == keepY) {
                return sp;
            }
        }
        return null;
    }

    /**
     * The spawn now standing where one read earlier stood, or null if it is gone.
     *
     * <p>Every structural edit reads its file again, so a {@link Spawn} held across one is no longer
     * the one in the list, and its offsets belong to text that has since moved (as {@link
     * ItemSpawns#live}).
     */
    public Spawn live(Spawn like) {
        if (like == null) {
            return null;
        }
        Spawn same = null;
        for (Spawn sp : spawns) {
            if (sp == like) {
                return sp;
            }
            if (same == null
                    && sp.file.equals(like.file)
                    && sp.id == like.id
                    && sp.x == like.x
                    && sp.y == like.y
                    && sp.z == like.z) {
                same = sp;
            }
        }
        return same;
    }

    /**
     * Deletes a spawn, taking its separating comma with it. Returns null, or the spawn itself when
     * it could not be removed.
     */
    public Spawn remove(Spawn spawn) {
        return removeAll(List.of(spawn)) == 1 ? null : spawn;
    }

    /**
     * Deletes several spawns at once, and returns how many went.
     *
     * <p>Together, not one after another: removing one reads its file again, and the offsets the
     * others were selected with then cut at the wrong places. Deleting eight npcs that way took out
     * four others and left halves of two joined into one (reported 2026-12-30).
     */
    public int removeAll(List<Spawn> wanted) {
        Map<Path, java.util.Set<Spawn>> byFile = new LinkedHashMap<>();
        for (Spawn w : wanted) {
            Spawn sp = live(w);
            if (sp != null && sp.entryFrom >= 0 && sources.get(sp.file) != null) {
                byFile.computeIfAbsent(
                                sp.file,
                                k ->
                                        java.util.Collections.newSetFromMap(
                                                new java.util.IdentityHashMap<>()))
                        .add(sp);
            }
        }
        int removed = 0;
        for (Map.Entry<Path, java.util.Set<Spawn>> e : byFile.entrySet()) {
            Path file = e.getKey();
            // Which ones they are in the file's order: that survives writing the pending moves in,
            // which can shift every offset (a coordinate gaining a digit).
            List<Integer> places = new ArrayList<>();
            List<Spawn> here = in(file);
            for (int i = 0; i < here.size(); i++) {
                if (e.getValue().contains(here.get(i))) {
                    places.add(i);
                }
            }
            sources.put(file, withMoves(file));
            reparseOne(file);
            here = in(file);
            // From the last to the first, so the offsets of those still to go stay true.
            String text = sources.get(file);
            for (int i = places.size() - 1; i >= 0; i--) {
                text = without(text, here.get(places.get(i)));
            }
            sources.put(file, text);
            dirty.add(file);
            reparseOne(file);
            removed += places.size();
        }
        return removed;
    }

    /** One file's spawns, in the order it lists them. */
    private List<Spawn> in(Path file) {
        List<Spawn> here = new ArrayList<>();
        for (Spawn sp : spawns) {
            if (file.equals(sp.file)) {
                here.add(sp);
            }
        }
        return here;
    }

    /** [text] without [spawn]'s entry, whose offsets must be true for it. */
    private static String without(String text, Spawn spawn) {
        // Swallow the comma on whichever side has one, so the array stays valid
        // whether this was the last entry or one in the middle.
        int from = spawn.entryFrom;
        int to = spawn.entryTo;
        int after = to;
        while (after < text.length() && Character.isWhitespace(text.charAt(after))) {
            after++;
        }
        if (after < text.length() && text.charAt(after) == ',') {
            to = after + 1;
            // And the indentation of the line the next entry starts on: leave
            // it and the file gains a line of trailing spaces every removal.
            while (to < text.length() && Character.isWhitespace(text.charAt(to))) {
                to++;
            }
        } else {
            int before = from - 1;
            while (before >= 0 && Character.isWhitespace(text.charAt(before))) {
                before--;
            }
            if (before >= 0 && text.charAt(before) == ',') {
                from = before;
            }
        }
        return text.substring(0, from) + text.substring(to);
    }

    /** Inserts a copy of a spawn straight after it, moved one tile east. */
    public Spawn duplicate(Spawn spawn) {
        if (spawn.entryFrom < 0) {
            return spawn;
        }
        flushMoves();
        String text = sources.get(spawn.file);
        if (text == null) {
            return spawn;
        }
        String entry = text.substring(spawn.entryFrom, spawn.entryTo);
        // One tile east, so the copy is visible instead of hidden exactly
        // underneath the original.
        String copy = entry.replaceFirst("(\"x\"\\s*:\\s*)" + spawn.x, "$1" + (spawn.x + 1));
        Path file = spawn.file;
        sources.put(
                file,
                new StringBuilder(text).insert(spawn.entryTo, "," + "\n  " + copy).toString());
        dirty.add(file);
        reparseOne(file);
        for (Spawn sp : spawns) {
            if (file.equals(sp.file)
                    && sp.id == spawn.id
                    && sp.x == spawn.x + 1
                    && sp.y == spawn.y) {
                return sp;
            }
        }
        return null;
    }

    /**
     * Appends a new spawn to one file, creating it if it does not exist yet.
     *
     * <p>New spawns land in a region-named file (e.g. 48_54.json) rather than one of the
     * hand-maintained area files, so adding an npc never reformats or reorders a list somebody
     * wrote by hand.
     *
     * @return the spawn now in the list, or null when the text could not be built
     */
    public Spawn add(Path file, int id, String name, int x, int y, int z) {
        String esc = name == null ? "" : name.replace("\\", "\\\\").replace("\"", "\\\"");
        String entry =
                "{\n    \"name\": \""
                        + esc
                        + "\",\n    \"id\": "
                        + id
                        + ",\n    \"x\": "
                        + x
                        + ",\n    \"y\": "
                        + y
                        + ",\n    \"z\": "
                        + z
                        + ",\n    \"direction\": \"S\",\n    \"walkRange\": 0\n  }";
        return append(file, entry, id, x, y, z);
    }

    /**
     * Appends a copy of another spawn's entry, put down somewhere else: every field it carries
     * comes along - direction, walk range, world, a shop - and only the position is rewritten.
     * Paste is a copy, not a new npc of the same id with everything set back to the defaults.
     *
     * @param entry the whole {@code { ... }} block, as {@link #entry} gave it
     * @return the spawn now in the list, or null when the text could not be built
     */
    public Spawn addCopy(Path file, String entry, int id, int x, int y, int z) {
        String placed = place(place(entry, "x", x), "y", y);
        boolean hasZ = Pattern.compile("\"z\"\\s*:").matcher(placed).find();
        Spawn sp = append(file, hasZ ? place(placed, "z", z) : placed, id, x, y, hasZ ? z : 0);
        // An entry with no z stands on plane 0; one pasted higher up has to say so.
        return sp != null && sp.z != z ? setField(sp, "z", String.valueOf(z), false) : sp;
    }

    /**
     * One position field's value replaced, where the reader takes it from: the first of its name in
     * the entry, quoted or not, the quotes left as they were.
     */
    private static String place(String entry, String key, int value) {
        Matcher m = Pattern.compile("\"" + key + "\"\\s*:\\s*\"?(\\d+)").matcher(entry);
        return m.find()
                ? entry.substring(0, m.start(1)) + value + entry.substring(m.end(1))
                : entry;
    }

    /** A spawn's whole entry as its file writes it, or null when it cannot be found there. */
    public String entry(Spawn spawn) {
        if (spawn.entryFrom < 0) {
            return null;
        }
        String text = sources.get(spawn.file);
        return text == null ? null : text.substring(spawn.entryFrom, spawn.entryTo);
    }

    /** Puts an entry at the end of a file's list, and finds the spawn it became. */
    private Spawn append(Path file, String entry, int id, int x, int y, int z) {
        // The file's moves first: it is reparsed below, and a drag only changed the numbers on its
        // Spawn
        // (moveTo). Reading sources.get(file) here sent every npc dragged in the file since back to
        // where
        // its text had it, as soon as the next npc was pasted or added (reported 2026-12-06: pasted
        // npcs,
        // dragged into place, jumped back at the next paste).
        String text = withMoves(file);
        if (text == null) {
            text = "[]\n";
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
        String built;
        if (empty) {
            built = text.substring(0, close) + "\n  " + entry + "\n" + text.substring(close);
        } else {
            // Comma straight after the previous entry's closing brace, so the
            // new entry indents like its neighbours instead of leaving the
            // comma on a line of its own.
            int prev = text.lastIndexOf('}', close);
            if (prev < 0) {
                return null;
            }
            built = text.substring(0, prev + 1) + ",\n  " + entry + "\n" + text.substring(prev + 1);
        }
        sources.put(file, built);
        dirty.add(file);
        reparseOne(file);
        // The last match: it went in at the end, and the place it was put may
        // already hold the same npc - pasting a copy straight onto its original.
        Spawn found = null;
        for (Spawn sp : spawns) {
            if (file.equals(sp.file) && sp.id == id && sp.x == x && sp.y == y && sp.z == z) {
                found = sp;
            }
        }
        return found;
    }

    /**
     * Sets one string or number field on a spawn, adding it if absent.
     *
     * @param quoted whether the value is written as a json string
     */
    public Spawn setField(Spawn spawn, String key, String value, boolean quoted) {
        if (spawn.entryFrom < 0) {
            return spawn;
        }
        flushMoves();
        String text = sources.get(spawn.file);
        if (text == null) {
            return spawn;
        }
        String entry = text.substring(spawn.entryFrom, spawn.entryTo);
        String written = quoted ? '"' + value.replace("\"", "\\\"") + '"' : value;
        Pattern field =
                Pattern.compile(
                        "(\"" + Pattern.quote(key) + "\"\\s*:\\s*)" + "(\"[^\"]*\"|[^,\\s}]+)");
        Matcher m = field.matcher(entry);
        String updated;
        if (m.find()) {
            updated =
                    entry.substring(0, m.start()) + m.group(1) + written + entry.substring(m.end());
        } else {
            // Appended after the last field rather than before the closing
            // brace, so the newline and indentation in front of that brace stay
            // exactly as they were. Rebuilding them put the brace in column 0.
            int close = entry.lastIndexOf('}');
            int end = close - 1;
            while (end >= 0 && Character.isWhitespace(entry.charAt(end))) {
                end--;
            }
            int lineStart = entry.lastIndexOf('\n', end);
            String indent = "    ";
            if (lineStart >= 0) {
                int q = lineStart + 1;
                while (q < entry.length() && entry.charAt(q) == ' ') {
                    q++;
                }
                if (q > lineStart + 1) {
                    indent = entry.substring(lineStart + 1, q);
                }
            }
            updated =
                    entry.substring(0, end + 1)
                            + ",\n"
                            + indent
                            + '"'
                            + key
                            + "\": "
                            + written
                            + entry.substring(end + 1);
        }
        return spliceEntry(spawn, spawn.entryFrom, spawn.entryTo, updated);
    }

    /** One field's current value, or null when the entry does not carry it. */
    public String field(Spawn spawn, String key) {
        if (spawn.entryFrom < 0) {
            return null;
        }
        String text = sources.get(spawn.file);
        if (text == null) {
            return null;
        }
        String entry = text.substring(spawn.entryFrom, spawn.entryTo);
        Matcher m =
                Pattern.compile(
                                "\""
                                        + Pattern.quote(key)
                                        + "\"\\s*:\\s*"
                                        + "(?:\"([^\"]*)\"|([^,\\s}]+))")
                        .matcher(entry);
        if (!m.find()) {
            return null;
        }
        return m.group(1) != null ? m.group(1) : m.group(2);
    }

    public boolean isDirty() {
        return !dirty.isEmpty();
    }

    public int dirtyFileCount() {
        return dirty.size();
    }

    /**
     * Writes the moved spawns back.
     *
     * <p>Each file is spliced from the end backwards, so replacing one number cannot shift the
     * offsets of the ones before it - which is the whole reason the offsets were recorded at parse
     * time rather than searched for again now.
     */
    public void save() throws IOException {
        refuseIfReadOnly();
        flushMoves();
        for (Path file : new ArrayList<>(dirty)) {
            String text = sources.get(file);
            if (text != null) {
                Files.writeString(file, text, StandardCharsets.UTF_8);
            }
        }
        dirty.clear();
        // The offsets in every Spawn describe the text as it was; the only safe
        // thing after writing is to read it all again.
        reparse();
    }

    private void reparse() {
        List<Path> paths = new ArrayList<>(sources.keySet());
        spawns.clear();
        files.clear();
        sources.clear();
        for (Path p : paths) {
            readFile(p);
        }
    }

    /**
     * The text of every file as it stands, for undo and for telling whether anything differs from
     * what was saved.
     *
     * <p>Pending moves included. The stored text catches up with a drag only at save, so a snapshot
     * of it alone lost every move made since: undoing one npc drag put back the drag before it too.
     */
    public Map<Path, String> snapshot() {
        Map<Path, String> out = new LinkedHashMap<>();
        for (Path file : sources.keySet()) {
            out.put(file, withMoves(file));
        }
        return out;
    }

    /** Replaces everything with a snapshot, reparsing from it. */
    public void restore(Map<Path, String> snap) {
        Map<Path, String> before = snapshot();
        spawns.clear();
        files.clear();
        // Dirty is kept, not cleared: the files the undone edit touched stay
        // marked, so save() writes their restored text back out. A file whose
        // text the restore changes is marked as well: undo past a save found
        // nothing marked, since the save had cleared it, and so never saved.
        sources.clear();
        for (Map.Entry<Path, String> e : snap.entrySet()) {
            if (!e.getValue().equals(before.get(e.getKey()))) dirty.add(e.getKey());
            parse(e.getKey(), e.getValue());
        }
    }

    /**
     * Bumped whenever the spawns change, so a cache built from them can tell that it is out of
     * date.
     *
     * <p>Asked for rather than announced. Every caller that edited a spawn was separately
     * responsible for throwing away the 3D models built from it, and five of the six had never been
     * told: moving an npc in the flags view, or relocating, duplicating or removing one from any
     * view, left the surface view drawing it where it used to be until the region was reloaded.
     */
    public int version() {
        return version;
    }

    public int count() {
        return spawns.size();
    }

    public List<String> fileNames() {
        return files;
    }
}
