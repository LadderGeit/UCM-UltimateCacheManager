package com.ucm.test;

import com.ucm.drops.DropJson;
import com.ucm.drops.DropTable;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/**
 * The drop-table reader, held to the one promise that matters: it must be able to rewrite a file
 * without changing it.
 *
 * <p>These files carry {@code //} comments naming the items, and nothing else records those names.
 * A parse-and-re-serialise editor would erase all of them on the first save. So the check is not
 * "does it parse" - it is "read every real file, write it back, and require the bytes to be
 * identical".
 *
 * <p>Pass the server's drop folder to run against the real thing: {@code java -cp out
 * com.ucm.test.DropTests <server>\data\npcs\drops}
 */
public final class DropTests {

    private static int passed = 0;
    private static final List<String> failures = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        fixtures();
        rates();
        addedMembersFollowTheFilesShape();

        if (args.length > 0) {
            File root = new File(args[0]);
            for (String world : new String[] {"eco", "pvp"}) {
                File dir = new File(root, world);
                if (!dir.isDirectory()) {
                    System.out.println("  (no " + world + " folder under " + root + ")");
                    continue;
                }
                roundTripsEveryFile(dir, world);
                reordersEveryFile(dir, world);
            }
            matchesTheServersOwnViewerOutput(root);
        } else {
            System.out.println("  (no drops path given - skipped the real-file checks)");
        }

        System.out.println();
        System.out.println(passed + " passed, " + failures.size() + " failed");
        for (String f : failures) System.out.println("  FAIL  " + f);
        System.exit(failures.isEmpty() ? 0 : 1);
    }

    // --- fixtures -----------------------------------------------------------

    /**
     * A key added to an object is laid out like the keys already in it.
     *
     * <p>It used to be a bare space whatever the file looked like, which is right for a drop table
     * - those are written {@code { "id": 4151, "min": 1 }} and a space is what sits between their
     * keys anyway. It is wrong for a file that puts one key per line: the new key landed on the end
     * of the previous line, and every diff of that file from then on carried the oddity.
     *
     * <p>The lead of the last member is reused rather than a shape being guessed at, so both files
     * get their own formatting back without this having to know which kind it is looking at.
     */
    private static void addedMembersFollowTheFilesShape() {
        String oneLine =
                """
                [{ "id": 4151, "min": 1 }]
                """;
        DropJson flat = DropJson.parse(oneLine);
        DropJson.Node entry = flat.root().elements().get(0);
        flat.putMember(entry, "max", "3");
        String flatOut = flat.serialize();
        check(
                "a one-line object keeps its key on the line",
                flatOut.contains(", \"max\": 3")
                        && flatOut.lines().count() == oneLine.lines().count());

        String perLine =
                """
                [
                  {
                    "id": 4151,
                    "min": 1
                  }
                ]
                """;
        DropJson tall = DropJson.parse(perLine);
        DropJson.Node tallEntry = tall.root().elements().get(0);
        tall.putMember(tallEntry, "max", "3");
        String tallOut = tall.serialize();
        check(
                "a one-key-per-line object gets a new line",
                tallOut.lines().count() == perLine.lines().count() + 1);
        boolean ownLine = false;
        for (String line : tallOut.lines().toList()) {
            if (line.trim().equals("\"max\": 3")) ownLine = true;
        }
        check("and the key sits on it with the file's own indent", ownLine);
        check("both still parse", reparses(flatOut) && reparses(tallOut));
    }

    private static void fixtures() {
        String sample =
                "[\n"
                    + "  {\n"
                    + "    \"ids\": [ 415, 416 ],\n"
                    + "    \"guaranteed\": [\n"
                    + "      { \"id\": 25775, \"min\": 1, \"max\": 1 } //Ashes\n"
                    + "    ],\n"
                    + "    \"tables\": [\n"
                    + "      {\n"
                    + "        \"name\": \"Weapons\",\n"
                    + "        \"weight\": 3,\n"
                    + "        \"items\": [\n"
                    + "          { \"id\": 4151, \"min\": 1, \"max\": 1, \"weight\": 50}, //Abyssal"
                    + " whip\n"
                    + "          { \"id\": 13265, \"min\": 1, \"max\": 1, \"weight\": 1,"
                    + " \"broadcast\": \"GLOBAL\"} //Abyssal dagger\n"
                    + "        ]\n"
                    + "      }\n"
                    + "    ]\n"
                    + "  }\n"
                    + "]\n";

        DropJson d = DropJson.parse(sample);
        check("an untouched file round-trips exactly", sample.equals(d.serialize()));

        DropJson.Node entry = d.root().elements().get(0);
        check("ids are read", d.intOf(entry.get("ids").elements().get(0)) == 415);

        DropJson.Node weapons = entry.get("tables").elements().get(0);
        check("table name is read", "Weapons".equals(d.stringOf(weapons.get("name"))));
        check("table weight is read", d.intOf(weapons.get("weight")) == 3);

        DropJson.Node whip = weapons.get("items").elements().get(0);
        check("item id is read", d.intOf(whip.get("id")) == 4151);
        check(
                "broadcast is seen only where present",
                !whip.has("broadcast")
                        && "GLOBAL"
                                .equals(
                                        d.stringOf(
                                                weapons.get("items")
                                                        .elements()
                                                        .get(1)
                                                        .get("broadcast"))));

        // The edit that matters, and the one a naive editor destroys the file on.
        d.setNumber(whip.get("weight"), 25);
        String edited = d.serialize();
        check(
                "the comments survive an edit",
                edited.contains("//Abyssal whip")
                        && edited.contains("//Abyssal dagger")
                        && edited.contains("//Ashes"));
        check("the new weight is written", edited.contains("\"weight\": 25}"));
        // "50" and "25" are both two characters, so a correct edit changes the
        // length not at all and exactly two characters in the middle.
        check(
                "nothing else moved",
                edited.length() == sample.length() && diffCount(sample, edited) == 2);

        // The three comment styles Gson's lenient reader accepts. All three are
        // in the real files; '#' turned up only when the round-trip ran.
        String hashes =
                "[\n  { #Rounded\n    \"ids\": [ 2647 ],\n"
                        + "    \"tables\": [ { \"name\": \"Drops\", \"weight\": 1, \"items\": [\n"
                        + "      #Warning: Quantities are guessed (min=1, max=1)\n"
                        + "      { \"id\": 6013, \"min\": 1, \"max\": 1, \"weight\": 1 } //Bone\n"
                        + "    ] } ]\n  }\n]\n";
        DropJson h = DropJson.parse(hashes);
        check("hash comments round-trip", hashes.equals(h.serialize()));
        check(
                "a hash comment does not swallow the item after it",
                h.intOf(
                                h.root()
                                        .elements()
                                        .get(0)
                                        .get("tables")
                                        .elements()
                                        .get(0)
                                        .get("items")
                                        .elements()
                                        .get(0)
                                        .get("id"))
                        == 6013);

        // Awkward shapes that appear in the real files.
        String odd =
                "[ { \"ids\":[1], /* block */ \"tables\": [ { \"name\":'Odd',\n"
                    + "  \"weight\":1, \"items\":[ {\"id\":1,\"min\":1,\"max\":1,\"weight\":1}, ] }"
                    + " ] } ]";
        check(
                "block comments, single quotes and trailing commas round-trip",
                odd.equals(DropJson.parse(odd).serialize()));

        String nested =
                "[{\"ids\":[1],\"tables\":[{\"name\":\"A\",\"weight\":1,"
                        + "\"tables\":[{\"name\":\"B\",\"weight\":1,\"items\":[]}]}]}]";
        DropJson n = DropJson.parse(nested);
        check("nested sub-tables round-trip", nested.equals(n.serialize()));
        check(
                "a nested table is reachable",
                "B"
                        .equals(
                                n.stringOf(
                                        n.root()
                                                .elements()
                                                .get(0)
                                                .get("tables")
                                                .elements()
                                                .get(0)
                                                .get("tables")
                                                .elements()
                                                .get(0)
                                                .get("name"))));
    }

    /**
     * The drop percentages, against LootTable.rollItems.
     *
     * <p>Worked by hand here rather than by reimplementing the formula, so the test would catch the
     * formula being wrong rather than agree with it.
     */
    private static void rates() {
        // Two tables, weights 3 and 1, so 75% / 25%.
        // Weapons holds 50 + 150 = 200 of item weight; Junk holds one weightless item.
        String text =
                "[{ \"ids\":[1], \"guaranteed\":[{\"id\":526,\"min\":1,\"max\":1}],\n"
                        + "  \"tables\":[\n"
                        + "    {\"name\":\"Weapons\",\"weight\":3,\"items\":[\n"
                        + "      {\"id\":4151,\"min\":1,\"max\":1,\"weight\":50},\n"
                        + "      {\"id\":1319,\"min\":1,\"max\":1,\"weight\":150}]},\n"
                        + "    {\"name\":\"Junk\",\"weight\":1,\"items\":[\n"
                        + "      {\"id\":532,\"min\":1,\"max\":3,\"weight\":0}]}\n"
                        + "  ]}]";

        DropTable t = new DropTable("Fixture", text);
        List<DropTable.Row> rows = t.rows();

        check("npc ids are read", t.npcIds().equals(java.util.List.of(1)));
        check("an npc file reads as an npc file", t.subject() == DropTable.Subject.NPC);
        check("keys are the npc ids, as text", t.keys().equals(java.util.List.of("1")));

        // A mystery box file is the same body under a different key. Everything
        // below this line in the editor is shared, so the only thing worth
        // asserting is that it is recognised and keyed correctly.
        String boxText =
                """
                [{"boxes":["GWD_MBOX","REGULAR_MBOX"],
                  "guaranteed":[{"id":995,"min":1,"max":1}],
                  "tables":[
                    {"name":"Rare","weight":1,"items":[
                      {"id":4151,"min":1,"max":1,"weight":1}]}
                  ]}]\
                """;
        DropTable box = new DropTable("gwd", boxText);
        check("a box file reads as a box file", box.subject() == DropTable.Subject.BOX);
        check(
                "keys are the box names",
                box.keys().equals(java.util.List.of("GWD_MBOX", "REGULAR_MBOX")));
        check("a box file has no npc ids", box.npcIds().isEmpty());
        check(
                "the rows engine works on a box file unchanged",
                box.rows().stream()
                        .anyMatch(r ->
                                r.type == DropTable.RowType.ITEM
                                        && r.itemId != null
                                        && r.itemId == 4151));

        DropTable.Row guaranteed = rowFor(rows, DropTable.RowType.ITEM, 526);
        check("a guaranteed drop is 100%", guaranteed != null && guaranteed.chance == 1.0);

        DropTable.Row header =
                rows.stream()
                        .filter(r ->
                                r.type == DropTable.RowType.TABLE_HEADER
                                        && "Weapons".equals(r.label))
                        .findFirst()
                        .orElse(null);
        check(
                "table share is weight over total (3/4)",
                header != null && Math.abs(header.chance - 0.75) < 1e-9);

        // 3/4 of the time Weapons is picked, then 50/200 of that.
        DropTable.Row whip = rowFor(rows, DropTable.RowType.ITEM, 4151);
        check(
                "a weighted item multiplies the two shares (0.75 * 0.25 = 18.75%)",
                whip != null && Math.abs(whip.chance - 0.1875) < 1e-9);
        check("its one-in reads correctly", "1 in 5".equals(DropTable.oneIn(whip.chance)));
        formatting();
        structuralEdits();
        viewerCopies();

        DropTable.Row sword = rowFor(rows, DropTable.RowType.ITEM, 1319);
        check(
                "the items in a table sum to the table's share",
                sword != null && Math.abs((whip.chance + sword.chance) - 0.75) < 1e-9);

        // The subtlety: rollItems adds a weight-0 item and keeps going, so it is
        // not a dead entry - it drops every time its table comes up.
        DropTable.Row junk = rowFor(rows, DropTable.RowType.ITEM, 532);
        check(
                "a weight-0 item takes its table's chance, not zero",
                junk != null && junk.alwaysWithTable && Math.abs(junk.chance - 0.25) < 1e-9);

        // Editing a weight must move the rates, through the same span machinery.
        t.json().setNumber(whip.weight, 150);
        DropTable.Row whipAgain = rowFor(t.rows(), DropTable.RowType.ITEM, 4151);
        check(
                "changing a weight changes the chance (now 0.75 * 0.5)",
                Math.abs(whipAgain.chance - 0.375) < 1e-9);
        check(
                "and the edit is still format-preserving",
                t.serialize().contains("\"id\":4151,\"min\":1,\"max\":1,\"weight\":150"));
    }

    /**
     * Adding, removing and reordering, which move punctuation rather than just values - and so are
     * the operations most likely to mangle a file.
     *
     * <p>The comment naming an item has to travel with the item. Everything here checks that as
     * well as the JSON staying valid.
     */
    private static void structuralEdits() {
        String base =
                "[{ \"ids\":[1], \"tables\":[\n"
                        + "  {\n"
                        + "    \"name\": \"Weapons\",\n"
                        + "    \"weight\": 3,\n"
                        + "    \"items\": [\n"
                        + "      { \"id\": 1, \"min\": 1, \"max\": 1, \"weight\": 10 }, //Alpha\n"
                        + "      { \"id\": 2, \"min\": 1, \"max\": 1, \"weight\": 20 }, //Beta\n"
                        + "      { \"id\": 3, \"min\": 1, \"max\": 1, \"weight\": 30 } //Gamma\n"
                        + "    ]\n"
                        + "  }\n"
                        + "]}]\n";

        // Untouched must still be identical, even now the machinery exists.
        check(
                "no structural change leaves the file alone",
                base.equals(DropJson.parse(base).serialize()));

        // Remove the middle item.
        DropJson d = DropJson.parse(base);
        DropJson.Node items = itemsOf(d);
        d.removeElement(items, items.elements().get(1));
        String removed = d.serialize();
        check(
                "removing an item takes its comment with it",
                !removed.contains("//Beta")
                        && removed.contains("//Alpha")
                        && removed.contains("//Gamma"));
        check("the file still parses after a removal", reparses(removed));
        check("a removal leaves two items", fixtureItemCount(DropJson.parse(removed)) == 2);

        // Remove the LAST item - the one carrying no trailing comma.
        d = DropJson.parse(base);
        items = itemsOf(d);
        d.removeElement(items, items.elements().get(2));
        String lastGone = d.serialize();
        check(
                "removing the last item does not strand a comma",
                reparses(lastGone)
                        && !lastGone.contains("//Gamma")
                        && !lastGone.replaceAll("//[^\n]*", "").matches("(?s).*,\\s*\\]\\s*.*"));

        // Move the first item to the end, which swaps who owns the comma.
        d = DropJson.parse(base);
        items = itemsOf(d);
        d.moveElement(items, items.elements().get(0), 2);
        String moved = d.serialize();
        check(
                "reordering keeps every comment",
                moved.contains("//Alpha") && moved.contains("//Beta") && moved.contains("//Gamma"));
        check("reordering actually reorders", moved.indexOf("//Alpha") > moved.indexOf("//Gamma"));
        check("the file still parses after a move", reparses(moved));
        check("no item was lost or gained", fixtureItemCount(DropJson.parse(moved)) == 3);

        // Add one.
        d = DropJson.parse(base);
        items = itemsOf(d);
        d.addElement(items, "{ \"id\": 4, \"min\": 1, \"max\": 1, \"weight\": 40 } //Delta");
        String added = d.serialize();
        check(
                "an added item parses back",
                reparses(added) && fixtureItemCount(DropJson.parse(added)) == 4);
        check(
                "the added item is last and keeps its comment",
                added.contains("//Delta") && added.indexOf("//Delta") > added.indexOf("//Gamma"));

        // A nested edit inside a reordered array must survive the rebuild.
        d = DropJson.parse(base);
        items = itemsOf(d);
        d.setNumber(items.elements().get(0).get("weight"), 99);
        d.moveElement(items, items.elements().get(0), 2);
        String both = d.serialize();
        check(
                "a value edit survives its element being moved",
                both.contains("\"weight\": 99")
                        && reparses(both)
                        && both.indexOf("//Alpha") > both.indexOf("//Gamma"));

        // A structural change must be visible in the rows straight away. It was
        // not: added and removed elements lived in the pending-change maps, so
        // rows() kept reporting the file as it was and a new drop never showed
        // up. The panel rebases through serialize() now, so this mirrors that.
        DropTable t = new DropTable("Fixture", base);
        int before = t.rows().size();
        DropJson.Node list = itemsOf(t.json());
        t.json().addElement(list, DropTable.newItemText(4, 1, 1, 40, "Delta"));
        DropTable rebased = new DropTable("Fixture", t.serialize());
        check("an added drop shows up in the rows", rebased.rows().size() == before + 1);
        check(
                "and it is the one that was added",
                rebased.rows().stream().anyMatch(r -> r.itemId != null && r.itemId == 4));

        t = new DropTable("Fixture", base);
        list = itemsOf(t.json());
        t.json().removeElement(list, list.elements().get(0));
        check(
                "a removed drop disappears from the rows",
                new DropTable("Fixture", t.serialize()).rows().size() == before - 1);

        // Broadcast is an optional member, so setting it has to create the key
        // and clearing it has to remove it rather than leave an empty string.
        d = DropJson.parse(base);
        DropJson.Node first = itemsOf(d).elements().get(0);
        check("no broadcast to begin with", !first.has("broadcast"));
        d.putMember(first, "broadcast", "\"GLOBAL\"");
        String withCast = d.serialize();
        check(
                "adding a broadcast writes a valid member",
                withCast.contains("\"broadcast\": \"GLOBAL\"") && reparses(withCast));
        check("adding a member keeps the comment on that line", withCast.contains("//Alpha"));
        check("the added member is readable back", "GLOBAL".equals(readBroadcast(withCast, 0)));

        d = DropJson.parse(withCast);
        d.putMember(itemsOf(d).elements().get(0), "broadcast", "\"FRIENDS\"");
        check(
                "changing an existing broadcast replaces it",
                "FRIENDS".equals(readBroadcast(d.serialize(), 0)));

        d = DropJson.parse(withCast);
        d.removeMember(itemsOf(d).elements().get(0), "broadcast");
        String cleared = d.serialize();
        check(
                "clearing a broadcast removes the key rather than blanking it",
                !cleared.contains("broadcast") && reparses(cleared) && cleared.contains("//Alpha"));
        check("clearing does not strand a comma", fixtureItemCount(DropJson.parse(cleared)) == 3);

        // Move to top and bottom, which the menu now offers directly.
        d = DropJson.parse(base);
        DropJson.Node arr = itemsOf(d);
        d.moveElementTo(arr, arr.elements().get(2), 0);
        String toTop = d.serialize();
        check(
                "move to top puts it first",
                reparses(toTop) && toTop.indexOf("//Gamma") < toTop.indexOf("//Alpha"));

        d = DropJson.parse(base);
        arr = itemsOf(d);
        d.moveElementTo(arr, arr.elements().get(0), Integer.MAX_VALUE);
        String toBottom = d.serialize();
        check(
                "move to bottom puts it last",
                reparses(toBottom) && toBottom.indexOf("//Alpha") > toBottom.indexOf("//Gamma"));
        check(
                "moving to an out-of-range index clamps rather than throwing",
                fixtureItemCount(DropJson.parse(toBottom)) == 3);

        // Dragging a drop into a different table: lift the text out of one list
        // and put it in another. The item has to survive intact.
        String two =
                "[{ \"ids\":[1], \"tables\":[\n"
                    + "  { \"name\":\"A\", \"weight\":1, \"items\":[\n"
                    + "      { \"id\": 1, \"min\": 1, \"max\": 2, \"weight\": 10, \"broadcast\":"
                    + " \"GLOBAL\" }, //Alpha\n"
                    + "      { \"id\": 2, \"min\": 1, \"max\": 1, \"weight\": 20 } //Beta\n"
                    + "  ]},\n"
                    + "  { \"name\":\"B\", \"weight\":1, \"items\":[\n"
                    + "      { \"id\": 3, \"min\": 1, \"max\": 1, \"weight\": 30 } //Gamma\n"
                    + "  ]}\n"
                    + "]}]\n";
        d = DropJson.parse(two);
        DropJson.Node listA =
                d.root().elements().get(0).get("tables").elements().get(0).get("items");
        DropJson.Node listB =
                d.root().elements().get(0).get("tables").elements().get(1).get("items");
        DropJson.Node alpha = listA.elements().get(0);
        String lifted = d.elementText(alpha);
        d.removeElement(listA, alpha);
        d.insertElement(listB, 0, lifted + " //Alpha");
        String across = d.serialize();
        check("a drop can be moved into another table", reparses(across));
        DropJson moved2 = DropJson.parse(across);
        DropJson.Node a2 =
                moved2.root().elements().get(0).get("tables").elements().get(0).get("items");
        DropJson.Node b2 =
                moved2.root().elements().get(0).get("tables").elements().get(1).get("items");
        check("it left the table it came from", a2.elements().size() == 1);
        check("it arrived in the other one", b2.elements().size() == 2);
        check(
                "and kept its amounts, weight and broadcast",
                moved2.intOf(b2.elements().get(0).get("max")) == 2
                        && moved2.intOf(b2.elements().get(0).get("weight")) == 10
                        && "GLOBAL".equals(moved2.stringOf(b2.elements().get(0).get("broadcast"))));
        // Landing in front of another drop, it needs a comma - before its name,
        // not after. After, the comma is part of the comment and the server's
        // reader finds two drops with nothing between them.
        check("a drop moved in front of another is still valid JSON", strictlyParses(across));
        check(
                "its comma comes before its name, not inside it",
                across.contains("}, //Alpha") && !across.contains("//Alpha,"));
        check("and no blank line is left behind", noBlankLines(across));

        // "Add item below": a new drop in the middle of a table.
        d = DropJson.parse(two);
        DropJson.Node middle =
                d.root().elements().get(0).get("tables").elements().get(0).get("items");
        d.insertElement(middle, 1, DropTable.newItemText(9, 1, 1, 5, "Iota"));
        String inserted = d.serialize();
        check("a drop inserted mid-table is valid JSON", strictlyParses(inserted));
        check(
                "and sits between its neighbours",
                inserted.indexOf("//Alpha") < inserted.indexOf("//Iota")
                        && inserted.indexOf("//Iota") < inserted.indexOf("//Beta"));
        check("with no blank line", noBlankLines(inserted));

        // Appended at the end, the old last drop gains the comma instead.
        d = DropJson.parse(two);
        DropJson.Node end = d.root().elements().get(0).get("tables").elements().get(1).get("items");
        d.addElement(end, DropTable.newItemText(8, 1, 1, 5, "Theta"));
        String appended = d.serialize();
        check("a drop added at the end is valid JSON", strictlyParses(appended));
        check("and leaves no blank line above it", noBlankLines(appended));

        // The guaranteed section, which two thirds of files do not have.
        DropTable noneYet = new DropTable("Fixture", base);
        check("the fixture has no guaranteed section", !noneYet.hasGuaranteed());
        noneYet.guaranteedList(true);
        DropTable created = new DropTable("Fixture", noneYet.serialize());
        check(
                "a guaranteed section can be added",
                created.hasGuaranteed() && reparses(created.serialize()));
        created.json()
                .addElement(
                        created.guaranteedList(false),
                        DropTable.newGuaranteedText(526, 1, 1, "Bones"));
        DropTable filled = new DropTable("Fixture", created.serialize());
        check(
                "a guaranteed drop lands in it and reads as 100%",
                filled.rows().stream()
                        .anyMatch(r -> r.itemId != null && r.itemId == 526 && r.chance == 1.0));
        check(
                "adding it did not disturb the tables",
                fixtureItemCount(DropJson.parse(filled.serialize())) == 3);

        filled.removeGuaranteed();
        DropTable stripped = new DropTable("Fixture", filled.serialize());
        check(
                "the guaranteed section can be removed again",
                !stripped.hasGuaranteed()
                        && reparses(stripped.serialize())
                        && fixtureItemCount(DropJson.parse(stripped.serialize())) == 3);

        // Renaming is just a string edit, but worth pinning down.
        d = DropJson.parse(base);
        DropJson.Node table = d.root().elements().get(0).get("tables").elements().get(0);
        d.setString(table.get("name"), "Rare weapons");
        check(
                "renaming a table changes only its name",
                d.serialize().contains("\"name\": \"Rare weapons\"")
                        && d.serialize().contains("//Alpha"));
    }

    private static String readBroadcast(String text, int index) {
        DropJson d = DropJson.parse(text);
        return d.stringOf(itemsOf(d).elements().get(index).get("broadcast"));
    }

    private static DropJson.Node itemsOf(DropJson d) {
        return d.root().elements().get(0).get("tables").elements().get(0).get("items");
    }

    private static boolean reparses(String text) {
        try {
            DropJson.parse(text);
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /**
     * Whether the server could read it, not just this editor.
     *
     * <p>{@link #reparses} goes through {@code DropJson}'s own parser, which is lenient enough to
     * take two array elements with no comma between them - and that is exactly how a moved drop's
     * comma got written inside its comment without a single test noticing. Gson needs the comma. So
     * this removes the comments and hands the rest to a strict parser.
     */
    private static boolean strictlyParses(String text) {
        StringBuilder out = new StringBuilder(text.length());
        char quote = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quote != 0) {
                out.append(c);
                if (c == '\\' && i + 1 < text.length()) out.append(text.charAt(++i));
                else if (c == quote) quote = 0;
                continue;
            }
            if (c == '"') {
                quote = c;
                out.append(c);
                continue;
            }
            if (c == '#' || (c == '/' && i + 1 < text.length() && text.charAt(i + 1) == '/')) {
                while (i < text.length() && text.charAt(i) != '\n') i++;
                out.append('\n');
                continue;
            }
            out.append(c);
        }
        try {
            com.ucm.engine.Json.parse(out.toString());
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** No line left empty or only whitespace - the fixtures have none of their own. */
    private static boolean noBlankLines(String text) {
        return !text.contains("\n\n")
                && !java.util.regex.Pattern.compile("\n[ \t]+\n").matcher(text).find();
    }

    /** Items in the single fixture table, as distinct from the file-wide count. */
    private static int fixtureItemCount(DropJson d) {
        return itemsOf(d).elements().size();
    }

    /**
     * The flattened copy the in-game drop viewer reads.
     *
     * <p>Rates worked out by hand, so this catches the formula being wrong rather than agreeing
     * with whatever it currently computes.
     */
    private static void viewerCopies() {
        // Tables 3 and 1 of 4. Weapons holds 50 + 150; Junk one weightless item.
        String text =
                "[{ \"ids\":[1,2], \"guaranteed\":[{\"id\":526,\"min\":1,\"max\":1}],\n"
                    + "  \"tables\":[\n"
                    + "    {\"name\":\"Weapons\",\"weight\":3,\"items\":[\n"
                    + "     "
                    + " {\"id\":4151,\"min\":1,\"max\":1,\"weight\":50,\"broadcast\":\"GLOBAL\"},\n"
                    + "      {\"id\":1319,\"min\":2,\"max\":5,\"weight\":150}]},\n"
                    + "    {\"name\":\"Junk\",\"weight\":1,\"items\":[\n"
                    + "      {\"id\":532,\"min\":1,\"max\":3,\"weight\":0}]}\n"
                    + "  ]}]";

        DropTable t = new DropTable("Fixture", text);
        String json = t.viewerJson();
        check("the viewer copy parses", reparses(json));

        DropJson v = DropJson.parse(json);
        List<DropJson.Node> got = v.root().elements();
        check(
                "guaranteed first, then each table in order",
                got.size() == 4
                        && v.intOf(got.get(0).get("itemid")) == 526
                        && v.intOf(got.get(1).get("itemid")) == 4151
                        && v.intOf(got.get(3).get("itemid")) == 532);
        check("a guaranteed drop is rate 1", v.intOf(got.get(0).get("dropRate")) == 1);

        // whip: 3/4 of the time Weapons, then 50/200 of that = 3/16 -> 1 in 6 (ceil)
        check(
                "a weighted drop rounds up the way the server does",
                v.intOf(got.get(1).get("dropRate")) == 6);
        check(
                "amounts are carried across",
                v.intOf(got.get(2).get("minAmount")) == 2
                        && v.intOf(got.get(2).get("maxAmount")) == 5);
        check(
                "broadcast is carried across, and only where set",
                "GLOBAL".equals(v.stringOf(got.get(1).get("broadcast")))
                        && !got.get(2).has("broadcast"));

        // Junk is 1/4 of rolls and its only item is weightless, so it drops
        // every time that table comes up: 1 in 4, not 1 in 2,147,483,647.
        check("a weight-0 drop takes its table's rate", v.intOf(got.get(3).get("dropRate")) == 4);

        // The number a player sees, against a real observation: the abyssal
        // dagger reads 1 in 3,488 in game at a 40% drop rate bonus, from a table
        // rate of 1 in 11,628.
        check(
                "the in-game rate halves, then applies the bonus (11,628 -> 3,488)",
                DropTable.inGameRate(11628, false, 40, false) == 3488);
        check("no bonus is just the halving", DropTable.inGameRate(11628, false, 0, false) == 5814);
        check(
                "Nex and npc 319 skip the halving",
                DropTable.inGameRate(11628, true, 0, false) == 11628);
        check(
                "a boost timer shaves another 5%",
                DropTable.inGameRate(11628, false, 0, true) == 5523);
        check("a guaranteed drop stays guaranteed", DropTable.inGameRate(1, false, 40, false) == 1);
        check(
                "a huge bonus cannot drive the rate below 1",
                DropTable.inGameRate(11628, false, 500, false) == 1);
        check(
                "the halving is integer division, like the server's",
                DropTable.inGameRate(7, false, 0, false) == 3);

        everyRateMatchesTheServersOwnArithmetic();
        theReductionIsAdjustableAndDefaultsToTheServersHalving();

        check(
                "Nex is recognised by its table name",
                new DropTable("Nex.json", "[{\"ids\":[11278],\"tables\":[]}]").exemptFromHalving());
        check(
                "npc 319 is recognised by its id",
                new DropTable("Whatever.json", "[{\"ids\":[319],\"tables\":[]}]")
                        .exemptFromHalving());
        check(
                "an ordinary table is not exempt",
                !new DropTable("Abyssal_demon.json", "[{\"ids\":[415],\"tables\":[]}]")
                        .exemptFromHalving());

        check(
                "a guaranteed-only table has no viewer copy at all",
                !new DropTable(
                                "g",
                                "[{\"ids\":[1],\"guaranteed\":"
                                        + "[{\"id\":526,\"min\":1,\"max\":1}]}]")
                        .hasViewerContent());
    }

    /**
     * The generator against the server's own output.
     *
     * <p>{@code LootTable.calculateAndSave} produced the {@code newDrops} files in bulk and has not
     * run since, so they are a real oracle for every table unchanged in the meantime. A perfect
     * match is not expected - the tables that have been edited are exactly the ones this feature
     * exists to fix - but a large majority must agree, and if the formula broke it would be near
     * zero rather than near ninety.
     */
    private static void matchesTheServersOwnViewerOutput(File root) throws Exception {
        File eco = new File(root, "eco"), viewer = new File(root, "newDrops");
        if (!eco.isDirectory() || !viewer.isDirectory()) {
            System.out.println("  (no newDrops folder - skipped the viewer oracle)");
            return;
        }
        File[] files = eco.listFiles(f -> f.getName().endsWith(".json"));
        if (files == null) return;

        int compared = 0, exact = 0, unparsable = 0;
        for (File f : files) {
            DropTable t;
            try {
                t =
                        new DropTable(
                                f.getName(),
                                new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
            } catch (RuntimeException e) {
                continue;
            }
            if (!t.hasViewerContent()) continue;
            String mine = t.viewerJson();
            try {
                DropJson.parse(mine);
            } catch (RuntimeException e) {
                unparsable++;
                continue;
            }
            for (int id : t.npcIds()) {
                File target = new File(viewer, id + ".json");
                if (!target.isFile()) continue;
                compared++;
                String theirs =
                        new String(Files.readAllBytes(target.toPath()), StandardCharsets.UTF_8);
                if (sameDrops(mine, theirs)) exact++;
            }
        }
        int percent = compared == 0 ? 0 : exact * 100 / compared;
        check(
                "every generated viewer copy is valid JSON (" + unparsable + " bad)",
                unparsable == 0);
        check(
                "matches the server's own generator on "
                        + exact
                        + " of "
                        + compared
                        + " npcs ("
                        + percent
                        + "%)",
                compared > 500 && percent >= 85);
        byteForByte(root);
    }

    /**
     * The same output, byte for byte - not merely the same drops.
     *
     * <p>Comparing parsed values let a purely cosmetic divergence through: {@code calculateAndSave}
     * fills a HashMap, so Gson writes {@code broadcast} first and ends the file without a newline.
     * Emitting the fields in the obvious order instead rewrote all 1,384 files with identical
     * meaning, which buries a real change in noise. Only files whose <em>drops</em> already agree
     * are compared, since the rest are legitimately different.
     */
    private static void byteForByte(File root) throws Exception {
        File eco = new File(root, "eco"), viewer = new File(root, "newDrops");
        if (!eco.isDirectory() || !viewer.isDirectory()) return;
        File[] files = eco.listFiles(f -> f.getName().endsWith(".json"));
        if (files == null) return;

        int compared = 0, identical = 0;
        String example = null;
        for (File f : files) {
            DropTable t;
            try {
                t =
                        new DropTable(
                                f.getName(),
                                new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
            } catch (RuntimeException e) {
                continue;
            }
            if (!t.hasViewerContent()) continue;
            String mine = t.viewerJson();
            for (int id : t.npcIds()) {
                File target = new File(viewer, id + ".json");
                if (!target.isFile()) continue;
                String theirs =
                        new String(Files.readAllBytes(target.toPath()), StandardCharsets.UTF_8);
                if (!sameDrops(mine, theirs)) continue; // genuinely changed, skip
                compared++;
                if (mine.equals(theirs)) identical++;
                else if (example == null) {
                    example = f.getName() + " npc " + id + ": " + firstDifference(mine, theirs);
                }
            }
        }
        check(
                "byte-identical on all "
                        + compared
                        + " unchanged npcs"
                        + (example == null ? "" : "  -> " + example),
                compared > 500 && identical == compared);
    }

    private static String firstDifference(String a, String b) {
        int i = 0;
        while (i < a.length() && i < b.length() && a.charAt(i) == b.charAt(i)) i++;
        return "at " + i + " mine=" + snippet(a, i) + " theirs=" + snippet(b, i);
    }

    private static String snippet(String s, int at) {
        return "\""
                + s.substring(Math.max(0, at - 10), Math.min(s.length(), at + 20))
                        .replace("\n", "\\n")
                + "\"";
    }

    /** Same drops in the same order, ignoring formatting. */
    private static boolean sameDrops(String a, String b) {
        return dropKeys(a).equals(dropKeys(b));
    }

    private static List<String> dropKeys(String json) {
        DropJson d = DropJson.parse(json);
        List<String> out = new ArrayList<>();
        for (DropJson.Node n : d.root().elements()) {
            out.add(
                    d.intOf(n.get("itemid"))
                            + " "
                            + d.intOf(n.get("minAmount"))
                            + "-"
                            + d.intOf(n.get("maxAmount"))
                            + " 1/"
                            + d.intOf(n.get("dropRate"))
                            + " "
                            + d.stringOf(n.get("broadcast")));
        }
        return out;
    }

    /**
     * How the numbers read. Run under a comma-decimal locale as well as a dot-decimal one, because
     * the bug this replaces only appeared in one of them - "1 in 11.622" and "100,000%" were both
     * locale artefacts.
     */
    private static void formatting() {
        java.util.Locale original = java.util.Locale.getDefault();
        try {
            for (java.util.Locale loc :
                    new java.util.Locale[] {java.util.Locale.US, java.util.Locale.GERMANY}) {
                java.util.Locale.setDefault(loc);
                String where = " [" + loc + "]";

                check(
                        "under a thousand stays exact" + where,
                        "1 in 232".equals(DropTable.oneIn(1 / 232.0)));
                check(
                        "a thousand reads as 1K" + where,
                        "1 in 1K".equals(DropTable.oneIn(1 / 1000.0)));
                check(
                        "no trailing .0 on a round K" + where,
                        "1 in 250K".equals(DropTable.oneIn(1 / 250_000.0)));
                check(
                        "one decimal where it earns its place" + where,
                        "1 in 11.6K".equals(DropTable.oneIn(1 / 11622.0)));
                check(
                        "millions abbreviate too" + where,
                        "1 in 1.5M".equals(DropTable.oneIn(1 / 1_500_000.0)));
                check(
                        "no thousands separator survives anywhere" + where,
                        !DropTable.oneIn(1 / 11622.0).contains(",")
                                && !DropTable.oneIn(1 / 250_000.0).contains("."));

                check("guaranteed is a flat 100%" + where, "100%".equals(DropTable.percent(1.0)));
                check(
                        "a common drop gets one decimal" + where,
                        "17.6%".equals(DropTable.percent(0.17647)));
                check(
                        "a rare one keeps three" + where,
                        "0.009%".equals(DropTable.percent(0.0000860)));
                check(
                        "the decimal mark matches the rate column" + where,
                        !DropTable.percent(0.17647).contains(","));
            }
        } finally {
            java.util.Locale.setDefault(original);
        }
    }

    private static DropTable.Row rowFor(List<DropTable.Row> rows, DropTable.RowType type, int id) {
        for (DropTable.Row r : rows) {
            if (r.type == type && r.itemId != null && r.itemId == id) return r;
        }
        return null;
    }

    /** How many characters differ, once length is accounted for. */
    private static int diffCount(String a, String b) {
        int i = 0;
        while (i < a.length() && i < b.length() && a.charAt(i) == b.charAt(i)) i++;
        int j = 0;
        while (j < a.length() - i
                && j < b.length() - i
                && a.charAt(a.length() - 1 - j) == b.charAt(b.length() - 1 - j)) j++;
        return Math.max(a.length(), b.length()) - i - j;
    }

    // --- the real files -----------------------------------------------------

    private static void roundTripsEveryFile(File dir, String world) throws Exception {
        File[] files = dir.listFiles(f -> f.getName().endsWith(".json"));
        if (files == null || files.length == 0) {
            fail(world + ": no .json files found in " + dir);
            return;
        }
        int ok = 0, commented = 0, items = 0;
        List<String> broken = new ArrayList<>();

        for (File f : files) {
            String text = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            if (text.contains("//")) commented++;
            try {
                DropJson d = DropJson.parse(text);
                if (text.equals(d.serialize())) ok++;
                else broken.add(f.getName() + " (rewrote differently)");
                items += countItems(d);
            } catch (RuntimeException e) {
                broken.add(f.getName() + " (" + e.getMessage() + ")");
            }
        }

        check(
                world
                        + ": all "
                        + files.length
                        + " files rewrite byte-identically"
                        + (broken.isEmpty()
                                ? ""
                                : "  -> " + broken.subList(0, Math.min(4, broken.size()))),
                ok == files.length);
        check(
                world + ": " + commented + " files carry // comments, and every one survived",
                broken.isEmpty() && commented > 0);
        System.out.println("        (" + items + " drop entries read across " + world + ")");
    }

    /**
     * Reordering, exercised on every real file rather than on a tidy fixture.
     *
     * <p>My fixture is uniformly indented with one item per line. The real files are not: some are
     * minified, some have block comments mid-array, some end an array with a trailing comma. Moving
     * the last element to the front is the operation that reshuffles the commas, so it is the one
     * worth running over all 1,400 of them.
     */
    private static void reordersEveryFile(File dir, String world) throws Exception {
        File[] files = dir.listFiles(f -> f.getName().endsWith(".json"));
        if (files == null) return;

        int moved = 0, broke = 0, lost = 0;
        List<String> bad = new ArrayList<>();
        for (File f : files) {
            String text = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            DropJson d;
            try {
                d = DropJson.parse(text);
            } catch (RuntimeException e) {
                continue;
            }

            DropJson.Node tables = firstTables(d);
            if (tables == null || tables.elements().size() < 2) continue;

            int before = countItems(d);
            int comments = countComments(text);
            d.moveElement(tables, tables.elements().get(tables.elements().size() - 1), -99);
            String after = d.serialize();
            moved++;

            try {
                DropJson round = DropJson.parse(after);
                if (countItems(round) != before) {
                    lost++;
                    bad.add(f.getName() + " item count");
                }
            } catch (RuntimeException e) {
                broke++;
                if (bad.size() < 4) bad.add(f.getName() + " -> " + e.getMessage());
            }
            if (countComments(after) != comments) {
                lost++;
                if (bad.size() < 4) bad.add(f.getName() + " lost a comment");
            }
        }

        check(
                world
                        + ": moved a table to the front in "
                        + moved
                        + " files, all still parse"
                        + (bad.isEmpty() ? "" : "  -> " + bad),
                broke == 0);
        check(world + ": no drops or comments lost in any of those " + moved, lost == 0);
    }

    private static DropJson.Node firstTables(DropJson d) {
        for (DropJson.Node entry : d.root().elements()) {
            DropJson.Node t = entry.get("tables");
            if (t != null && !t.elements().isEmpty()) return t;
        }
        return null;
    }

    private static int countComments(String text) {
        int n = 0;
        for (String line : text.split("\n")) {
            if (line.contains("//") || line.contains("#")) n++;
        }
        return n;
    }

    private static int countItems(DropJson d) {
        int n = 0;
        for (DropJson.Node entry : d.root().elements()) {
            DropJson.Node g = entry.get("guaranteed");
            if (g != null) n += g.elements().size();
            n += countTables(entry.get("tables"));
        }
        return n;
    }

    private static int countTables(DropJson.Node tables) {
        if (tables == null) return 0;
        int n = 0;
        for (DropJson.Node t : tables.elements()) {
            DropJson.Node items = t.get("items");
            if (items != null) n += items.elements().size();
            n += countTables(t.get("tables")); // Nex nests them
        }
        return n;
    }

    /**
     * The reduction is a number now, and 50 has to mean exactly what the hard-coded halving meant.
     *
     * <p>The percentage is applied in integer arithmetic for this reason: at 50 it must reproduce
     * {@code dropRate /= 2} on every input, odd ones included, or every rate in the column shifts
     * by one for servers that never changed the setting.
     */
    private static void theReductionIsAdjustableAndDefaultsToTheServersHalving() {
        int[] rates = {2, 3, 7, 9, 15, 99, 100, 101, 1000, 11628, 999999, 2000000};

        String firstBad = null;
        for (int rate : rates) {
            int viaPercent = DropTable.inGameRate(rate, false, 50, 0, false);
            int viaHalving = Math.max(1, rate <= 1 ? 1 : rate / 2);
            if (viaPercent != viaHalving && firstBad == null) {
                firstBad = "1 in " + rate + ": " + viaPercent + " against " + viaHalving;
            }
        }
        check(
                "50% is the server's halving exactly" + (firstBad == null ? "" : " - " + firstBad),
                firstBad == null);

        check("the default is the halving", DropTable.DEFAULT_REDUCTION == 50);
        check(
                "the four-argument form still uses it",
                DropTable.inGameRate(11628, false, 0, false)
                        == DropTable.inGameRate(11628, false, 50, 0, false));

        // And the rest of the range does something sensible.
        check(
                "no reduction leaves the table rate alone",
                DropTable.inGameRate(1000, false, 0, 0, false) == 1000);
        check("75% takes it to a quarter", DropTable.inGameRate(1000, false, 75, 0, false) == 250);
        check(
                "a reduction and a bonus compound, in that order",
                DropTable.inGameRate(1000, false, 50, 40, false) == 300);
        check(
                "an exempt table ignores the reduction entirely",
                DropTable.inGameRate(1000, true, 75, 0, false) == 1000);
        check(
                "nothing can drive a rate below 1",
                DropTable.inGameRate(2, false, 99, 0, false) == 1);
    }

    /**
     * The server's own arithmetic, transcribed from {@code NPCCombat} where the roll actually
     * happens.
     *
     * <p>Deliberately written the awkward way the server writes it, compound assignments and all.
     * {@code dropRate *= 0.95} on an int truncates at that step, and again at the bonus - so the
     * order of the three operations and where each one loses its fraction is the whole behaviour. A
     * tidier version of this that rounded once at the end would agree with the server on most
     * inputs and quietly disagree on the ones players notice.
     *
     * <pre>
     * if (dropRate &lt;= 1) continue;
     * if (npcId != 319 &amp;&amp; !name.equalsIgnoreCase("nex")) dropRate /= 2;
     * if (player.dropRateBoostTimer.remaining() &gt; 0) dropRate *= 0.95;
     * float dropRateBonus = 1 - (player.calculateDropRate() / 100f);
     * dropRate *= dropRateBonus;
     * if (Random.get(dropRate) == 0) { ... }
     * </pre>
     */
    private static int serverRate(int dropRate, boolean exempt, int bonusPercent, boolean boosted) {
        if (!exempt) dropRate /= 2;
        if (boosted) dropRate *= 0.95;
        float dropRateBonus = 1 - (bonusPercent / 100f);
        dropRate *= dropRateBonus;
        return dropRate;
    }

    /**
     * The In game column against the server, across every combination that matters rather than the
     * handful of worked examples above.
     *
     * <p>The server clamps nothing, so a rate it drives to 0 is compared against the editor's floor
     * of 1: {@code Random.get(0)} is the server's problem and not something the editor should
     * imitate.
     */
    private static void everyRateMatchesTheServersOwnArithmetic() {
        int[] rates = {2, 3, 7, 8, 15, 100, 128, 1000, 5000, 11628, 100000, 2000000};
        int[] bonuses = {0, 1, 5, 12, 20, 40, 55, 73, 95};
        int checked = 0;
        String firstBad = null;

        for (int rate : rates) {
            for (int bonus : bonuses) {
                for (boolean exempt : new boolean[] {false, true}) {
                    for (boolean boosted : new boolean[] {false, true}) {
                        int mine = DropTable.inGameRate(rate, exempt, bonus, boosted);
                        int theirs = Math.max(1, serverRate(rate, exempt, bonus, boosted));
                        checked++;
                        if (mine != theirs && firstBad == null) {
                            firstBad =
                                    "1 in "
                                            + rate
                                            + ", bonus "
                                            + bonus
                                            + "%"
                                            + (exempt ? ", exempt" : "")
                                            + (boosted ? ", boosted" : "")
                                            + " - editor says "
                                            + mine
                                            + ", server says "
                                            + theirs;
                        }
                    }
                }
            }
        }
        check(
                "all "
                        + checked
                        + " rates match the server's own arithmetic"
                        + (firstBad == null ? "" : " - " + firstBad),
                firstBad == null);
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

    private static void fail(String what) {
        failures.add(what);
        System.out.println("  FAIL  " + what);
    }
}
