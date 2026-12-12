package com.ucm.test;

import com.ucm.toml.ItemSpawns;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Ground items, and the file they are edited in place inside.
 *
 * <p>java -cp out com.ucm.test.ItemSpawnsTests "&lt;data/items/spawns&gt;"
 *
 * <p>These files are hand-written and every entry carries a trailing {@code // snape grass} naming
 * what the id is. That is the whole reason the reader is a regex over kept text rather than a JSON
 * round trip, and it is also what the two bugs here were about: an insert that went between an
 * entry and its comment moved every comment onto the wrong item, and a removal that skipped
 * backwards over whitespace to find its comma walked into the comment text and left the comma
 * behind. Both files still parsed afterwards, which is exactly why they need a test rather than an
 * eye.
 *
 * <p>Everything runs in a temporary folder. The path argument is optional and only used to read the
 * real spawns, never to write them.
 */
public final class ItemSpawnsTests {

    private static int passed = 0;
    private static final List<String> failures = new ArrayList<>();

    private static final String COMMENTED =
            """
            [
              {"id": 231, "x": 2506, "y": 3755, "z": 0}, // snape grass
              {"id": 231, "x": 2536, "y": 3765, "z": 0} // snape grass
            ]
            """;

    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("ucm-item-spawns");
        try {
            readsEveryEntry(dir);
            addKeepsCommentsWithTheirOwnEntry(dir);
            addThenRemoveLeavesTheFileAsItWas(dir);
            removingFromTheMiddleKeepsTheRest(dir);
            removingTheOnlyEntryLeavesAnEmptyArray(dir);
            undoRestoresTheText(dir);
            aStaleSpawnStillNamesTheRightEntry(dir);
            movingRewritesTheEntryAndKeepsItsComment(dir);
            if (args.length > 0 && !args[0].isBlank()) {
                readsTheRealFolder(Path.of(args[0]));
            }
        } finally {
            delete(dir);
        }

        System.out.println();
        System.out.println(passed + " passed, " + failures.size() + " failed");
        for (String f : failures) {
            System.out.println("  FAILED: " + f);
        }
        if (!failures.isEmpty()) {
            System.exit(1);
        }
    }

    private static void readsEveryEntry(Path dir) throws Exception {
        Path file = write(dir, "a.json", COMMENTED);
        ItemSpawns s = ItemSpawns.load(dir);
        check("reads both entries", s.count() == 2);
        ItemSpawns.Spawn first = s.all().get(0);
        check(
                "with their id and position",
                first.id == 231 && first.x == 2506 && first.y == 3755 && first.z == 0);
        check(
                "and the file they came from",
                file.getFileName().toString().equals(first.fileName()));
        clear(dir);
    }

    /**
     * The insert goes after the comment, and the comma before it.
     *
     * <p>Splicing between the brace and the comment leaves valid text and a file whose every label
     * now names the entry below it - a corruption that reads perfectly.
     */
    private static void addKeepsCommentsWithTheirOwnEntry(Path dir) throws Exception {
        Path file = write(dir, "a.json", COMMENTED);
        ItemSpawns s = ItemSpawns.load(dir);
        s.add(file, 995, 3104, 3512, 0);
        s.save();

        String[] lines = Files.readString(file, StandardCharsets.UTF_8).split("\n");
        String added = null;
        int commented = 0;
        for (String line : lines) {
            if (line.contains("\"id\": 995")) {
                added = line;
            }
            if (line.contains("231") && line.contains("snape grass")) {
                commented++;
            }
        }
        check("the added entry is on its own line", added != null);
        check("carrying no comment of its own", added != null && !added.contains("//"));
        check("and both original comments stay on their own entries", commented == 2);
        clear(dir);
    }

    private static void addThenRemoveLeavesTheFileAsItWas(Path dir) throws Exception {
        Path file = write(dir, "a.json", COMMENTED);
        ItemSpawns s = ItemSpawns.load(dir);
        s.add(file, 995, 3104, 3512, 0);
        s.save();

        ItemSpawns back = ItemSpawns.load(dir);
        ItemSpawns.Spawn added = null;
        for (ItemSpawns.Spawn sp : back.all()) {
            if (sp.id == 995) {
                added = sp;
            }
        }
        check("the added item reads back", added != null);
        back.remove(added);
        back.save();
        // Byte for byte. A trailing comma or a line of leftover indentation
        // would still parse, and would still be a diff on every file touched.
        check(
                "add then remove leaves the file byte for byte as it was",
                COMMENTED.equals(Files.readString(file, StandardCharsets.UTF_8)));
        clear(dir);
    }

    private static void removingFromTheMiddleKeepsTheRest(Path dir) throws Exception {
        Path file =
                write(
                        dir,
                        "a.json",
                        """
                        [
                          {"id": 1, "x": 10, "y": 20, "z": 0},
                          {"id": 2, "x": 11, "y": 21, "z": 0},
                          {"id": 3, "x": 12, "y": 22, "z": 0}
                        ]
                        """);
        ItemSpawns s = ItemSpawns.load(dir);
        ItemSpawns.Spawn middle = null;
        for (ItemSpawns.Spawn sp : s.all()) {
            if (sp.id == 2) {
                middle = sp;
            }
        }
        s.remove(middle);
        s.save();
        ItemSpawns back = ItemSpawns.load(dir);
        check("removing the middle entry leaves two", back.count() == 2);
        String text = Files.readString(file, StandardCharsets.UTF_8);
        check("and no doubled comma", !text.contains(",,"));
        check("and nothing left of the one removed", !text.contains("\"id\": 2"));
        clear(dir);
    }

    private static void removingTheOnlyEntryLeavesAnEmptyArray(Path dir) throws Exception {
        Path file =
                write(
                        dir,
                        "a.json",
                        """
                        [
                          {"id": 7, "x": 1, "y": 2, "z": 0}
                        ]
                        """);
        ItemSpawns s = ItemSpawns.load(dir);
        s.remove(s.all().get(0));
        s.save();
        String text = Files.readString(file, StandardCharsets.UTF_8);
        check("removing the only entry leaves nothing to read", ItemSpawns.load(dir).count() == 0);
        check(
                "and an array that still opens and closes",
                text.contains("[") && text.contains("]") && !text.contains("{"));
        clear(dir);
    }

    private static void undoRestoresTheText(Path dir) throws Exception {
        Path file = write(dir, "a.json", COMMENTED);
        ItemSpawns s = ItemSpawns.load(dir);
        var before = s.snapshot();
        s.add(file, 995, 3104, 3512, 0);
        check("the addition is there to undo", s.count() == 3);
        s.restore(before);
        check("restoring the snapshot puts the count back", s.count() == 2);
        s.save();
        check(
                "and writes the original text back",
                COMMENTED.equals(Files.readString(file, StandardCharsets.UTF_8)));
        clear(dir);
    }

    /**
     * A selection survives an edit to the entry beside it.
     *
     * <p>Every edit reparses the file and replaces the Spawn objects that came from it, so anything
     * holding one - the map editor's selection, a drag in flight - is holding an entry that is no
     * longer in the list and whose byte offsets point into text that has moved. Acting on it by
     * those offsets would cut somewhere else in the file.
     */
    private static void aStaleSpawnStillNamesTheRightEntry(Path dir) throws Exception {
        Path file =
                write(
                        dir,
                        "a.json",
                        """
                        [
                          {"id": 1, "x": 10, "y": 20, "z": 0},
                          {"id": 2, "x": 11, "y": 21, "z": 0},
                          {"id": 3, "x": 12, "y": 22, "z": 0}
                        ]
                        """);
        ItemSpawns s = ItemSpawns.load(dir);
        ItemSpawns.Spawn third = null;
        ItemSpawns.Spawn first = null;
        for (ItemSpawns.Spawn sp : s.all()) {
            if (sp.id == 3) {
                third = sp;
            }
            if (sp.id == 1) {
                first = sp;
            }
        }
        // Held from before the edit, exactly as a selection is.
        ItemSpawns.Spawn held = third;
        s.remove(first);
        check("the held entry is not the one in the list any more", !s.all().contains(held));
        check(
                "but it still resolves to the entry it named",
                s.live(held) != null && s.live(held).id == 3);
        s.remove(held);
        s.save();
        String text = Files.readString(file, StandardCharsets.UTF_8);
        check("so removing by a stale entry removes that entry", !text.contains("\"id\": 3"));
        check("and leaves the one in between alone", text.contains("\"id\": 2"));
        check("with nothing left dangling", !text.contains(",,") && !text.contains(",\n]"));
        clear(dir);
    }

    /**
     * A move edits the numbers in place rather than re-adding the entry.
     *
     * <p>Remove-then-add would strand the {@code // snape grass} on the entry above and write the
     * item into the region-named file instead of the one somebody kept it in.
     */
    private static void movingRewritesTheEntryAndKeepsItsComment(Path dir) throws Exception {
        Path file = write(dir, "a.json", COMMENTED);
        ItemSpawns s = ItemSpawns.load(dir);
        ItemSpawns.Spawn moved = s.moveTo(s.all().get(0), 3104, 3512);
        check(
                "the move reports where the item ended up",
                moved != null && moved.x == 3104 && moved.y == 3512);
        check("and does not add a second entry", s.count() == 2);
        s.save();
        String text = Files.readString(file, StandardCharsets.UTF_8);
        check(
                "the new coordinates are in the file",
                text.contains("\"x\": 3104") && text.contains("\"y\": 3512"));
        check("the old ones are gone", !text.contains("2506"));
        String[] lines = text.split("\n");
        boolean labelled = false;
        for (String line : lines) {
            if (line.contains("3104") && line.contains("snape grass")) {
                labelled = true;
            }
        }
        check("and the entry keeps its own comment", labelled);
        // Back where it started, byte for byte: a move that reformats the file
        // is a diff on every line it touches.
        s.moveTo(moved, 2506, 3755);
        s.save();
        check(
                "moving it back leaves the file as it was",
                COMMENTED.equals(Files.readString(file, StandardCharsets.UTF_8)));
        clear(dir);
    }

    /** Read-only, against the real folder when one is given. */
    private static void readsTheRealFolder(Path dir) throws Exception {
        if (!Files.isDirectory(dir)) {
            System.out.println("  skip  no folder at " + dir);
            return;
        }
        ItemSpawns s = ItemSpawns.load(dir);
        long raw = 0;
        try (var walk = Files.walk(dir)) {
            for (Path p :
                    (Iterable<Path>) walk.filter(x -> x.toString().endsWith(".json"))::iterator) {
                raw += Files.readString(p, StandardCharsets.UTF_8).split("\"id\"").length - 1;
            }
        }
        // Every entry, not most of them - the npc reader silently dropped three
        // quarters of its own files for a year by being one character stricter.
        check(
                "every entry in the real folder is read (" + s.count() + " of " + raw + ")",
                s.count() == raw && raw > 0);
    }

    // ----------------------------------------------------------- plumbing ---

    private static Path write(Path dir, String name, String text) throws Exception {
        Path file = dir.resolve(name);
        Files.writeString(file, text, StandardCharsets.UTF_8);
        return file;
    }

    private static void clear(Path dir) throws Exception {
        try (var list = Files.list(dir)) {
            for (Path p : (Iterable<Path>) list::iterator) {
                Files.deleteIfExists(p);
            }
        }
    }

    private static void delete(Path dir) {
        try {
            clear(dir);
            Files.deleteIfExists(dir);
        } catch (Exception ignored) {
            // A temp folder left behind is not worth failing a test run over.
        }
    }

    private static void check(String what, boolean ok) {
        if (ok) {
            passed++;
            System.out.println("  ok    " + what);
        } else {
            failures.add(what);
            System.out.println("  FAIL  " + what);
        }
    }
}
