package com.ucm.test;

import com.ucm.item.ItemCache;
import com.ucm.item.ItemRenderer;
import com.ucm.item.ItemToml;
import com.ucm.model.rl.ModelDefinition;

import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/**
 * Headless checks for the item editor.
 *
 * <p>java -cp out com.ucm.test.ItemTests [pathToTomlRoot]
 *
 * <p>The important one is the round-trip: an editor that cannot hand a TOML back unchanged has no
 * business writing to it. The render checks confirm the pipeline actually produces pixels and that
 * a recolour changes them, which is the whole point of the preview.
 */
public final class ItemTests {

    private static int passed = 0;
    private static final List<String> failures = new ArrayList<>();

    private static final String FIXTURE =
            "id = 30446\n"
                    + "name = \"Donator mystery chest\"\n"
                    + "xan2d = 194\n"
                    + "inventory_model = 59332\n"
                    + "replace_color = [[22410, 22416]]\n"
                    + "interface_options = [\n"
                    + "\t\"Open\",\n"
                    + "\t\"\",\n"
                    + "\t\"Drop\",\t\n"
                    + "]\n";

    public static void main(String[] args) throws Exception {
        parsesFlatKeys();
        roundTripsFixture();
        handlesMultiLineArrays();
        setRawReplacesInPlace();
        setRawLeavesNeighboursAlone();
        readsColourPairs();
        paramsKeepTheirWrapper();
        readsEquipmentBonuses();

        if (args.length > 0) {
            roundTripRealItems(new File(args[0]));
            rendersAndRecolours(new File(args[0]));
        } else {
            System.out.println("  (no cache path given - skipped the real-item checks)");
        }

        System.out.println();
        System.out.println(passed + " passed, " + failures.size() + " failed");
        for (String f : failures) System.out.println("  FAIL  " + f);
        System.exit(failures.isEmpty() ? 0 : 1);
    }

    // --- the flat TOML model ------------------------------------------------

    private static void parsesFlatKeys() {
        ItemToml t = ItemToml.parse(FIXTURE);
        eq("reads an int", Integer.valueOf(194), t.getInt("xan2d"));
        eq("reads a quoted string", "Donator mystery chest", t.getString("name"));
        eq("reads the model id", Integer.valueOf(59332), t.getInt("inventory_model"));
        ok("absent key is null", t.getInt("nope") == null);
    }

    private static void roundTripsFixture() {
        eq("fixture round-trips unchanged", FIXTURE, ItemToml.parse(FIXTURE).serialize());
    }

    private static void handlesMultiLineArrays() {
        ItemToml t = ItemToml.parse(FIXTURE);
        String raw = t.getRaw("interface_options");
        ok(
                "multi-line value spans its lines",
                raw != null && raw.contains("\"Open\"") && raw.contains("]"));
        ok("the key after a multi-line array is still found", t.has("replace_color"));
        // A key declared before the array must not be swallowed by it.
        eq("keys before the array survive", Integer.valueOf(194), t.getInt("xan2d"));
    }

    private static void setRawReplacesInPlace() {
        ItemToml t = ItemToml.parse(FIXTURE);
        t.setRaw("xan2d", "512");
        eq("value replaced", Integer.valueOf(512), t.getInt("xan2d"));
        ok("only one xan2d line", countOf(t.serialize(), "xan2d = ") == 1);
        eq("neighbour untouched", "Donator mystery chest", t.getString("name"));
    }

    private static void setRawLeavesNeighboursAlone() {
        ItemToml t = ItemToml.parse(FIXTURE);
        t.setRaw("replace_color", "[[1, 2], [3, 4]]");
        String out = t.serialize();
        ok("multi-line array still intact", out.contains("interface_options = [\n\t\"Open\","));
        eq("new pairs read back", 2, t.getPairs("replace_color").size());
    }

    /**
     * Showing a param without its wrapper must not rewrite the file's type.
     *
     * <p>Params are stored as {@code 1 = "int(82)"}. The editor shows the 82, because a column of
     * {@code "int(82)"} is four characters of noise around every number and the numbers are what
     * anyone is scanning. The wrapper has to come back exactly as it left, though, and it is
     * rebuilt from the original rather than guessed from the new text - otherwise typing digits
     * into a {@code str} param would silently retype it as an int, and the server would read a
     * different value than the one that was there.
     */
    private static void paramsKeepTheirWrapper() {
        ok(
                "an int param shows as its number",
                "82".equals(com.ucm.item.ItemFields.paramInner("\"int(82)\"")));
        ok(
                "a str param shows as its text",
                "Attack".equals(com.ucm.item.ItemFields.paramInner("\"str(Attack)\"")));
        ok("a bare value shows as itself", "7".equals(com.ucm.item.ItemFields.paramInner("7")));
        ok("a negative reads back", "-4".equals(com.ucm.item.ItemFields.paramInner("\"int(-4)\"")));

        ok(
                "editing an int keeps int",
                "\"int(99)\"".equals(com.ucm.item.ItemFields.paramRewrap("\"int(82)\"", "99")));
        ok(
                "digits typed into a str stay a str",
                "\"str(99)\"".equals(com.ucm.item.ItemFields.paramRewrap("\"str(Attack)\"", "99")));
        ok(
                "a bare value gains no wrapper",
                "9".equals(com.ucm.item.ItemFields.paramRewrap("7", "9")));

        // The property that actually matters: unchanged in, unchanged out.
        String[] originals = {
            "\"int(82)\"", "\"str(Attack)\"", "\"int(0)\"", "\"int(-1)\"", "7", "\"str()\"",
        };
        boolean stable = true;
        for (String raw : originals) {
            String back =
                    com.ucm.item.ItemFields.paramRewrap(
                            raw, com.ucm.item.ItemFields.paramInner(raw));
            if (!raw.equals(back)) {
                stable = false;
                System.out.println("      " + raw + " came back as " + back);
            }
        }
        ok("showing then writing a param leaves it byte-identical", stable);
    }

    /**
     * Equipment bonuses, read and written the way the sidebar does it.
     *
     * <p>Written against a fixture rather than the server's own 5.2MB file, so the check is about
     * this code and not about whichever cache happens to be plugged in.
     */
    private static void readsEquipmentBonuses() throws Exception {
        // A text block, so the JSON is the JSON. Built by concatenation it
        // needed an escape for every quote and one for each line break, and
        // the line breaks matter here - the write check below counts how many
        // lines changed.
        String fixture =
                """
                [
                {"id": 1, "name": "Whip", "equip_slot": 3, "weight": 0.45, "slash_attack_bonus": 82, "melee_strength_bonus": 82, "crush_attack_bonus": 0, "attack_level": 70, "weapon_type": "WHIP"},
                {"id": 2, "name": "Body", "equip_slot": 4, "range_defence_bonus": 133, "magic_attack_bonus": -15, "two_handed": true},
                {"id": 3, "name": "Odd", "equip_slot": 5, "ranged_defence_bonus": 7, "fishing_level": 71},
                {"id": 4, "name": "Coins", "weight": 0.0, "protect_value": 3}
                ]
                """;
        java.io.File f = java.io.File.createTempFile("ucm-stats", ".json");
        f.deleteOnExit();
        java.nio.file.Files.writeString(f.toPath(), fixture);
        com.ucm.item.ItemStats stats = com.ucm.item.ItemStats.readFrom(f);

        ok("only the equipable entries are kept", stats.size() == 3);
        ok("a plain item is not equipment", stats.of(4) == null);

        com.ucm.item.ItemStats.Stats whip = stats.of(1);
        ok("the whip loaded", whip != null);
        eq("its slot is the weapon slot", "Weapon", com.ucm.item.ItemStats.slotName(whip.slot));
        eq("its slash bonus reads", Integer.valueOf(82), whip.value("slash_attack_bonus"));
        ok("a zero in the file reads as unset", whip.value("crush_attack_bonus") == null);
        eq("strength reads", Integer.valueOf(82), whip.value("melee_strength_bonus"));
        eq("the level requirement reads", Integer.valueOf(70), whip.value("attack_level"));
        eq("the weapon type reads", "WHIP", whip.weaponType);
        ok("it is not two-handed", !whip.twoHanded);
        ok("its weight reads", whip.weight != null && Math.abs(whip.weight - 0.45) < 1e-9);

        com.ucm.item.ItemStats.Stats body = stats.of(2);
        eq("range_defence_bonus reads", Integer.valueOf(133), body.value("range_defence_bonus"));
        eq(
                "a negative bonus keeps its sign",
                Integer.valueOf(-15),
                body.value("magic_attack_bonus"));
        ok("two_handed reads", body.twoHanded);

        // Deliberately NOT read. Gson binds item_info.json to field names, so a
        // key the server does not declare is dropped and the bonus never applies
        // in game; reading it here would have this panel disagree with the
        // server. Four entries in the real file are mis-keyed this way.
        ok(
                "a key the server does not declare is ignored",
                stats.of(3).value("ranged_defence_bonus") == null);

        // A skill outside the standing six still gets a row, or a harpoon could
        // never say what it needs.
        boolean fishingRow = false;
        for (com.ucm.item.ItemStats.Stat st : com.ucm.item.ItemStats.rowsFor(stats.of(3))) {
            if (st.key.equals("fishing_level")) fishingRow = true;
        }
        ok("a requirement outside the standing set still gets a row", fishingRow);

        ok(
                "a file that is not there reads as empty",
                !com.ucm.item.ItemStats.readFrom(new java.io.File("no-such-file.json"))
                        .available());

        writesEquipmentBonuses(f, fixture);
    }

    /**
     * Editing a bonus changes that bonus and nothing else in the file.
     *
     * <p>This is the editor writing into the server's own data, so the check is not only "did the
     * number change" but "did anything else". The file is hand-maintained and 25,652 entries long;
     * a save that reformatted it would be a diff nobody could review and the kind of thing noticed
     * weeks later.
     */
    private static void writesEquipmentBonuses(java.io.File f, String before) throws Exception {
        java.util.Map<String, Integer> changes = new java.util.LinkedHashMap<>();
        changes.put("slash_attack_bonus", 90); // an existing key
        changes.put("stab_attack_bonus", 5); // one the entry lacks
        changes.put("melee_strength_bonus", 0); // zero means remove
        ok("the write reports success", com.ucm.item.ItemStats.write(f, 1, changes));

        com.ucm.item.ItemStats after = com.ucm.item.ItemStats.readFrom(f);
        com.ucm.item.ItemStats.Stats whip = after.of(1);
        eq("an existing bonus is updated", Integer.valueOf(90), whip.value("slash_attack_bonus"));
        eq("a new bonus is added", Integer.valueOf(5), whip.value("stab_attack_bonus"));
        ok("a bonus set to zero is removed", whip.value("melee_strength_bonus") == null);
        eq("an untouched bonus is untouched", Integer.valueOf(70), whip.value("attack_level"));

        com.ucm.item.ItemStats.Stats other = after.of(2);
        eq("another entry is untouched", Integer.valueOf(133), other.value("range_defence_bonus"));

        String text = java.nio.file.Files.readString(f.toPath());
        ok(
                "the file did not lose its other entries",
                text.contains("\"Coins\"") && text.contains("\"Odd\""));
        ok("the untouched lines are byte-identical", sameExceptEntry(before, text));

        ok(
                "writing to an id the file has no entry for reports failure",
                !com.ucm.item.ItemStats.write(f, 987654, changes));
    }

    /** True when every line but the edited entry's came through unchanged. */
    private static boolean sameExceptEntry(String before, String after) {
        // String.lines() rather than a split on an escape - the point of this
        // check is the file's exact bytes, so the comparison should not itself
        // be doing anything clever with line endings.
        java.util.List<String> a = before.lines().toList();
        java.util.List<String> b = after.lines().toList();
        if (a.size() != b.size()) return false;
        int differing = 0;
        for (int k = 0; k < a.size(); k++) {
            if (!a.get(k).equals(b.get(k))) differing++;
        }
        return differing == 1;
    }

    private static void readsColourPairs() {
        ItemToml t = ItemToml.parse(FIXTURE);
        List<int[]> pairs = t.getPairs("replace_color");
        eq("one pair", 1, pairs.size());
        eq("from", 22410, pairs.get(0)[0]);
        eq("to", 22416, pairs.get(0)[1]);
        eq("formats back in dumper style", "[[22410, 22416]]", ItemToml.formatPairs(pairs));
    }

    // --- against the real cache --------------------------------------------

    private static void roundTripRealItems(File tomlRoot) throws Exception {
        List<File> files = new ArrayList<>();
        for (String layer : new String[] {"0_jagex", "1_patches"}) {
            File[] kids =
                    new File(tomlRoot, layer + "/item")
                            .listFiles(f -> f.isFile() && f.getName().endsWith(".toml"));
            if (kids != null) for (File f : kids) files.add(f);
        }
        if (files.isEmpty()) {
            fail("no item tomls under " + tomlRoot);
            return;
        }

        int bad = 0;
        for (File f : files) {
            String text = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            if (!ItemToml.parse(text).serialize().equals(text)) {
                bad++;
                if (bad <= 3) System.out.println("    differs: " + f);
            }
        }
        System.out.println("  round-tripped " + files.size() + " item tomls");
        ok("every real item toml round-trips", bad == 0);
    }

    private static void rendersAndRecolours(File tomlRoot) throws Exception {
        ItemCache cache = new ItemCache(tomlRoot);

        // Find any item with both a usable model and at least one recolour -
        // that is the case the editor exists to serve.
        // The recolour has to actually match a face colour on this model.
        // Plenty of items carry replace_color entries whose "from" value never
        // occurs in their inventory model - those are no-ops, and picking one
        // would test nothing.
        Integer chosen = null;
        ModelDefinition model = null;
        int scanned = 0, noOpRecolours = 0;
        for (Integer id : cache.itemIds()) {
            ItemCache.ItemEntry e = cache.load(id);
            List<int[]> ps = e.pairs("replace_color");
            if (ps.isEmpty()) continue;
            Integer m = e.getInt("inventory_model");
            if (m == null) continue;
            ModelDefinition def = cache.model(m);
            if (def == null || def.faceCount == 0 || def.faceColors == null) continue;
            scanned++;
            if (!matchesAnyFace(def, ps)) {
                noOpRecolours++;
                continue;
            }
            chosen = id;
            model = def;
            break;
        }
        System.out.println(
                "  scanned "
                        + scanned
                        + " recoloured items, "
                        + noOpRecolours
                        + " had no matching face before a usable one was found");
        if (chosen == null) {
            fail("found no recoloured item with a usable model");
            return;
        }

        ItemCache.ItemEntry entry = cache.load(chosen);
        List<int[]> pairs = entry.pairs("replace_color");
        System.out.println(
                "  rendering item "
                        + chosen
                        + " ("
                        + entry.getString("name")
                        + "), model "
                        + entry.getInt("inventory_model")
                        + ", "
                        + model.faceCount
                        + " faces, "
                        + pairs.size()
                        + " recolour(s)");

        ItemRenderer.View view = new ItemRenderer.View();
        view.xan2d = orZero(entry.getInt("xan2d"));
        view.yan2d = orZero(entry.getInt("yan2d"));
        view.zan2d = orZero(entry.getInt("zan2d"));
        Integer zoom = entry.getInt("zoom2d");
        view.zoom2d = zoom == null ? 1000 : zoom;

        int bg = 0xFF000000;
        BufferedImage plain = ItemRenderer.render(model, view, List.of(), List.of(), 160, 160, bg);
        ok("render produced non-blank pixels", nonBackground(plain, bg) > 200);

        BufferedImage recoloured = ItemRenderer.render(model, view, pairs, List.of(), 160, 160, bg);
        ok("recoloured render is still non-blank", nonBackground(recoloured, bg) > 200);
        ok("the recolour actually changed pixels", differingPixels(plain, recoloured) > 0);

        // A silhouette must not change just because colours did.
        ok(
                "silhouette is unchanged by recolouring",
                nonBackground(plain, bg) == nonBackground(recoloured, bg));
    }

    /** True when at least one pair's "from" colour occurs on the model. */
    private static boolean matchesAnyFace(ModelDefinition def, List<int[]> pairs) {
        for (int[] pair : pairs) {
            short from = (short) pair[0];
            for (short c : def.faceColors) if (c == from) return true;
        }
        return false;
    }

    private static int orZero(Integer v) {
        return v == null ? 0 : v;
    }

    private static int nonBackground(BufferedImage img, int bg) {
        int n = 0;
        for (int y = 0; y < img.getHeight(); y++) {
            for (int x = 0; x < img.getWidth(); x++) if (img.getRGB(x, y) != bg) n++;
        }
        return n;
    }

    private static int differingPixels(BufferedImage a, BufferedImage b) {
        int n = 0;
        for (int y = 0; y < a.getHeight(); y++) {
            for (int x = 0; x < a.getWidth(); x++) if (a.getRGB(x, y) != b.getRGB(x, y)) n++;
        }
        return n;
    }

    // --- tiny harness -------------------------------------------------------

    private static int countOf(String haystack, String needle) {
        int n = 0, i = 0;
        while ((i = haystack.indexOf(needle, i)) >= 0) {
            n++;
            i += needle.length();
        }
        return n;
    }

    private static void ok(String what, boolean condition) {
        if (condition) passed++;
        else failures.add(what);
    }

    private static void eq(String what, Object expected, Object actual) {
        boolean same = expected == null ? actual == null : expected.equals(actual);
        if (same) passed++;
        else failures.add(what + "  (expected <" + expected + ">, got <" + actual + ">)");
    }

    private static void fail(String what) {
        failures.add(what);
    }
}
