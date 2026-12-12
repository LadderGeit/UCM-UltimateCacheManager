package com.ucm.test;

import com.ucm.item.ItemCache;
import com.ucm.toml.CachePaths;
import com.ucm.toml.DefActions;
import com.ucm.toml.Defs;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The one rule about patch layers, which cost a live server its GE clerks.
 *
 * <p>java -cp out com.ucm.test.PatchTests "&lt;cache/toml&gt;"
 *
 * <p>Layers replace each other <em>file by file</em>. The packer does not merge their contents: a
 * patch file is the definition, and whatever it leaves out is gone rather than inherited from the
 * stock entry underneath. This was assumed to work the other way round and the assumption was never
 * checked against the packed cache - so the options editor wrote {@code id} and {@code actions}
 * alone, npc 2148 packed to 42 bytes with no models, and five clerks stood at home as minimap dots
 * with nothing to draw. Two slayer helmets packed to two bytes the same way.
 *
 * <p>Everything below runs in a temporary cache. The path argument is optional and read-only: it
 * audits a real cache for entries a patch has stripped.
 */
public final class PatchTests {

    private static int passed = 0;
    private static final List<String> failures = new ArrayList<>();

    /** A stock npc with everything an npc needs to be drawn. */
    private static final String STOCK_NPC =
            """
            id = 90
            name = "GE Clerk"
            actions = [
            	"View-Offers",
            	"Search-item",
            	"hidden",
            	"hidden",
            	"hidden",
            ]
            size = 1
            models = [
            	215,
            	246,
            ]
            seq_idle = 808
            ambient = 20
            """;

    private static final String STOCK_ITEM =
            """
            id = 90
            name = "Slayer helmet"
            cost = 40000
            inventory_model = 42707
            members = true
            """;

    public static void main(String[] args) throws Exception {
        // Named "toml", because that is how CachePaths finds a cache: pointed at
        // anything else it resolves nothing, every layer list comes back empty,
        // and a test asserting "no models here" passes without reading a file.
        Path root = Files.createTempDirectory("ucm-patches").resolve("toml");
        Files.createDirectories(root);
        try {
            aPartialPatchIsNotFilledInFromStock(root);
            aNewOptionsPatchCarriesTheWholeDefinition(root);
            anExistingPatchIsEditedInPlace(root);
            optionsGoToThePatchLayerNotTheLastOneByName(root);
            aFirstItemEditCarriesTheWholeDefinition(root);
            aPatchedItemDoesNotInheritTheStockEntry(root);
            heldListingsStillNoticeANewLayer(root);
            anEditToAPatchLayerDoesNotRereadTheStockOne(root);
            aSavedItemIsOwnedByItsLayerStraightAway(root);
            if (args.length > 0 && !args[0].isBlank()) {
                noPatchInTheRealCacheStripsAnEntry(Path.of(args[0]));
            }
        } finally {
            delete(root);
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

    /**
     * The editor has to show what will be packed, including when it is broken.
     *
     * <p>Merging the layers key by key made a stripped npc look healthy in the 3D view while the
     * game could not draw it at all - the tool disagreeing with the game about data the tool exists
     * to check.
     */
    private static void aPartialPatchIsNotFilledInFromStock(Path root) throws Exception {
        cache(root);
        write(root, "1_patches/npc/90.toml", "id = 90\nactions = [\n\t\"Talk-to\",\n]\n");

        Defs npcs = Defs.npcs(CachePaths.from(root.resolve("0_jagex")));
        Defs.Def def = npcs.get(90);
        check("a patch that omits the models leaves the npc with none", def.models.isEmpty());
        check("and with no name, exactly as the packer will write it", def.name.isEmpty());
        check("the options it does set are the ones that survive", def.actions.contains("Talk-to"));
        clear(root);
    }

    private static void aNewOptionsPatchCarriesTheWholeDefinition(Path root) throws Exception {
        cache(root);
        DefActions actions = DefActions.npcs(CachePaths.from(root.resolve("0_jagex")));
        Path written = actions.write(90, List.of("View-offers", "Search-item", "", "", ""));

        String text = Files.readString(written, StandardCharsets.UTF_8);
        check(
                "a first options edit writes into the patch layer",
                written.toString().replace('\\', '/').contains("1_patches/npc/90.toml"));
        check("and carries the models over", text.contains("models = ["));
        check("and the name", text.contains("name = \"GE Clerk\""));
        check(
                "and every other field of the definition",
                text.contains("seq_idle = 808") && text.contains("ambient = 20"));
        check(
                "with the new options in place of the old",
                text.contains("\"View-offers\"") && !text.contains("\"View-Offers\""));

        // And what the game will see, read back the way the game reads it.
        Defs.Def def = Defs.npcs(CachePaths.from(root.resolve("0_jagex"))).get(90);
        check("so the npc still has an appearance afterwards", !def.models.isEmpty());
        clear(root);
    }

    /**
     * An existing patch is somebody's definition, and may leave fields out on purpose - a noted
     * item carries a template and no model of its own.
     */
    private static void anExistingPatchIsEditedInPlace(Path root) throws Exception {
        cache(root);
        write(
                root,
                "1_patches/npc/90.toml",
                "id = 90\nname = \"Custom clerk\"\nmodels = [7]\nactions = [\n\t\"Trade\",\n]\n");

        DefActions.npcs(CachePaths.from(root.resolve("0_jagex")))
                .write(90, List.of("Bank", "", "", "", ""));
        String text = read(root, "1_patches/npc/90.toml");
        check(
                "editing an existing patch keeps its own name",
                text.contains("name = \"Custom clerk\""));
        check("and its own models rather than the stock ones", text.contains("models = [7]"));
        check("and does not drag the stock fields in", !text.contains("seq_idle"));
        check(
                "while the options are the new ones",
                text.contains("\"Bank\"") && !text.contains("\"Trade\""));
        clear(root);
    }

    /**
     * Layers sort by name, so the top one is whatever sorts last. Writing an npc's options into a
     * themed layer would leave it outranking the general patch layer for every other tool reading
     * the same id.
     */
    private static void optionsGoToThePatchLayerNotTheLastOneByName(Path root) throws Exception {
        cache(root);
        Files.createDirectories(root.resolve("1_slayer"));

        Path written =
                DefActions.npcs(CachePaths.from(root.resolve("0_jagex")))
                        .write(90, List.of("Talk-to", "", "", "", ""));
        String where = written.toString().replace('\\', '/');
        check(
                "a themed layer sorting above 1_patches is not written to",
                !where.contains("1_slayer"));
        check("the general patch layer is", where.contains("1_patches"));
        clear(root);
    }

    private static void aFirstItemEditCarriesTheWholeDefinition(Path root) throws Exception {
        cache(root);
        ItemCache cache = new ItemCache(root.toFile());
        ItemCache.ItemEntry entry = cache.load(90);
        entry.set("is_tradeable", "true");
        entry.save();

        String text = read(root, "1_patches/item/90.toml");
        check(
                "making a stock item tradeable keeps its model",
                text.contains("inventory_model = 42707"));
        check("and its name", text.contains("name = \"Slayer helmet\""));
        check("and its cost", text.contains("cost = 40000"));
        check("while carrying the edit", text.contains("is_tradeable = true"));
        clear(root);
    }

    /**
     * An item the patch layer owns is read from the patch alone.
     *
     * <p>A custom item usually reuses a stock id that held something else entirely, so inheriting
     * its fields shows another item's data as this one's. It is how deleting the two recolours on
     * Training amulet 30477 made five appear: the stock 30477 is a Raging echoes bronze trophy, and
     * with the key gone from the patch the read fell through to the trophy's.
     */
    private static void aPatchedItemDoesNotInheritTheStockEntry(Path root) throws Exception {
        cache(root);
        // Stock 90 is the slayer helmet from STOCK_ITEM; the patch is a
        // different item that happens to reuse the id, as customs do.
        write(
                root,
                "1_patches/item/90.toml",
                "id = 90\nname = \"Training amulet\"\ninventory_model = 59367\n"
                        + "replace_color = [[43074, 926], [43086, 1709]]\n");

        ItemCache cache = new ItemCache(root.toFile());
        ItemCache.ItemEntry entry = cache.load(90);
        check("the patch's own name is shown", "Training amulet".equals(entry.getString("name")));
        check("and its own model", entry.getInt("inventory_model") == 59367);
        check("and its own two recolours", entry.pairs("replace_color").size() == 2);
        check("nothing of the stock item leaks in", entry.getInt("cost") == null);

        entry.setPairs("replace_color", new java.util.ArrayList<>());
        check(
                "deleting them leaves none, rather than the stock entry's",
                entry.pairs("replace_color").isEmpty());
        clear(root);
    }

    /**
     * The layer list is held between calls, and has to notice a new one.
     *
     * <p>Listing the cache root costs 0.6ms and {@code ItemCache.load} asked three times per item,
     * which was 57 of the 105 seconds a name-index rebuild took. Holding the answer is what makes
     * the item picker open in a quarter of a second - and what would quietly hide a layer if the
     * folder's timestamp were the only thing watched, since a filesystem may round it to as much as
     * two seconds.
     */
    private static void heldListingsStillNoticeANewLayer(Path root) throws Exception {
        cache(root);
        check("the sandbox starts with two layers", com.ucm.toml.Layers.under(root).size() == 2);

        // Straight after the read, so a coarse timestamp would still read stale.
        Files.createDirectories(root.resolve("2_later").resolve("item"));
        com.ucm.toml.Layers.forget();
        check(
                "a layer added afterwards is seen",
                com.ucm.toml.Layers.under(root).contains("2_later"));
        check(
                "and is not lost again on the next read",
                com.ucm.toml.Layers.under(root).contains("2_later"));
        clear(root);
    }

    /**
     * Which layer owns an item is answered from a held directory listing, so saving one has to take
     * that listing again - otherwise the editor goes on believing the item is stock and writes the
     * next edit somewhere else.
     */
    private static void aSavedItemIsOwnedByItsLayerStraightAway(Path root) throws Exception {
        cache(root);
        ItemCache cache = new ItemCache(root.toFile());
        check("a stock-only item is not patched", !cache.isPatched(90));

        ItemCache.ItemEntry entry = cache.load(90);
        entry.set("is_tradeable", "true");
        entry.save();
        check("and is patched the moment it is saved", cache.isPatched(90));
        clear(root);
    }

    /**
     * The audit that found the damage, against a real cache.
     *
     * <p>A patch that names no models and no template leaves the entry with no appearance at all.
     * Notes, placeholders and transform shells take theirs from somewhere else and are not the
     * problem.
     */
    private static void noPatchInTheRealCacheStripsAnEntry(Path tomlRoot) throws Exception {
        if (!Files.isDirectory(tomlRoot)) {
            System.out.println("  skip  no cache at " + tomlRoot);
            return;
        }
        List<String> stripped = new ArrayList<>();
        for (String kind : List.of("npc", "object", "item")) {
            for (String layer : com.ucm.toml.Layers.under(tomlRoot)) {
                if (com.ucm.toml.Layers.isStock(layer)) {
                    continue;
                }
                Path dir = tomlRoot.resolve(layer).resolve(kind);
                if (!Files.isDirectory(dir)) {
                    continue;
                }
                try (var list = Files.list(dir)) {
                    for (Path f : (Iterable<Path>) list::iterator) {
                        String name = f.getFileName().toString();
                        if (!name.endsWith(".toml")) {
                            continue;
                        }
                        Path stock =
                                tomlRoot.resolve(com.ucm.toml.Layers.stock(tomlRoot))
                                        .resolve(kind)
                                        .resolve(name);
                        if (!Files.isRegularFile(stock) || !hasAppearance(stock)) {
                            continue;
                        }
                        if (!hasAppearance(f) && !derivesAppearance(f)) {
                            stripped.add(layer + "/" + kind + "/" + name);
                        }
                    }
                }
            }
        }
        check("no patch strips an entry of its appearance " + stripped, stripped.isEmpty());
    }

    private static final Pattern APPEARANCE =
            Pattern.compile("(?m)^(models|model_types|inventory_model)\\s*=");
    private static final Pattern DERIVED =
            Pattern.compile(
                    "(?m)^(noted_template|noted_id|placeholder_template_id|placeholder_id|transforms)\\s*=");

    private static boolean hasAppearance(Path file) throws Exception {
        return APPEARANCE.matcher(Files.readString(file, StandardCharsets.UTF_8)).find();
    }

    private static boolean derivesAppearance(Path file) throws Exception {
        Matcher m = DERIVED.matcher(Files.readString(file, StandardCharsets.UTF_8));
        return m.find();
    }

    // ----------------------------------------------------------- plumbing ---

    private static void cache(Path root) throws Exception {
        write(root, "0_jagex/npc/90.toml", STOCK_NPC);
        write(root, "0_jagex/item/90.toml", STOCK_ITEM);
        Files.createDirectories(root.resolve("1_patches"));
    }

    private static void write(Path root, String where, String text) throws Exception {
        Path file = root.resolve(where);
        Files.createDirectories(file.getParent());
        Files.writeString(file, text, StandardCharsets.UTF_8);
    }

    private static String read(Path root, String where) throws Exception {
        return Files.readString(root.resolve(where), StandardCharsets.UTF_8);
    }

    private static void clear(Path root) throws Exception {
        try (var walk = Files.walk(root)) {
            List<Path> all = new ArrayList<>();
            walk.forEach(all::add);
            all.sort((a, b) -> b.getNameCount() - a.getNameCount());
            for (Path p : all) {
                if (!p.equals(root)) {
                    Files.deleteIfExists(p);
                }
            }
        }
    }

    private static void delete(Path root) {
        try {
            clear(root);
            Files.deleteIfExists(root);
        } catch (Exception ignored) {
            // A temp folder left behind is not worth failing a run over.
        }
    }

    /**
     * An edit to a patch layer re-reads that layer, not the whole cache.
     *
     * <p>The name index used to be all or nothing: its stamp covered every layer, so renaming one
     * item invalidated it and the next browser to open paid a pass over all 31,132 item tomls -
     * fifteen seconds, measured, for a change to one file. Patch layers are small (708, 176, 151,
     * 20 and 1 files here), so the ids they touch can be resolved one at a time and the rest of the
     * stored index kept: 0.7 seconds for the same edit.
     *
     * <p>Four things have to hold, and the last two are the ones that would rot quietly. An edit
     * and an addition must show. A <em>deletion</em> must show too, which needs the index to
     * remember which ids a patch owned last time - a removed file is in no listing and looks like
     * nothing happened. And a change to the stock layer must still read everything, because that
     * means a repack and the index has nothing trustworthy left in it.
     */
    private static void anEditToAPatchLayerDoesNotRereadTheStockOne(Path root) throws Exception {
        clear(root);
        Path stock = root.resolve("0_jagex").resolve("item");
        Path patch = root.resolve("1_patches").resolve("item");
        Files.createDirectories(stock);
        Files.createDirectories(patch);
        for (int i = 1; i <= 400; i++) {
            Files.writeString(stock.resolve(i + ".toml"), "stock " + i);
        }
        for (int i = 1; i <= 8; i++) {
            Files.writeString(patch.resolve(i + ".toml"), "patched " + i);
        }
        Path[] dirs = {stock, patch};
        int[] fullReads = {0};

        java.util.function.IntFunction<String> resolve =
                id -> {
                    for (Path dir : new Path[] {patch, stock}) {
                        Path f = dir.resolve(id + ".toml");
                        if (Files.isRegularFile(f)) {
                            try {
                                return Files.readString(f).trim();
                            } catch (java.io.IOException e) {
                                return null;
                            }
                        }
                    }
                    return null;
                };
        java.util.function.Supplier<java.util.Map<Integer, String>> readAll =
                () -> {
                    fullReads[0]++;
                    java.util.Map<Integer, String> all = new java.util.LinkedHashMap<>();
                    for (Path dir : new Path[] {stock, patch}) {
                        try (var listing = Files.list(dir)) {
                            for (Path f : (Iterable<Path>) listing::iterator) {
                                String n = String.valueOf(f.getFileName());
                                int id = Integer.parseInt(n.substring(0, n.indexOf('.')));
                                String v = resolve.apply(id);
                                if (v != null && !v.isEmpty()) {
                                    all.put(id, v);
                                }
                            }
                        } catch (java.io.IOException e) {
                            return null;
                        }
                    }
                    return all;
                };

        com.ucm.Caches.forget(root.toFile());
        java.util.Map<Integer, String> cold =
                com.ucm.Caches.names("indextest", root, dirs, readAll, resolve);
        check("a cold index reads every layer", fullReads[0] == 1);
        check("the patch layer wins over stock", "patched 3".equals(cold.get(3)));
        check("stock supplies the rest", "stock 300".equals(cold.get(300)));

        // The stamp is a second-resolution timestamp, so a change made inside
        // the same second as the build is invisible to it - as it would be to
        // any stamp of the kind. Waiting is what makes the test test anything.
        settle();
        Files.writeString(patch.resolve("3.toml"), "renamed 3");
        com.ucm.Caches.forget(root.toFile());
        fullReads[0] = 0;
        java.util.Map<Integer, String> edited =
                com.ucm.Caches.names("indextest", root, dirs, readAll, resolve);
        check("an edited patch does not re-read the stock layer", fullReads[0] == 0);
        check("the edit is visible straight away", "renamed 3".equals(edited.get(3)));
        check("stock names came through untouched", "stock 300".equals(edited.get(300)));
        check("no id was dropped", edited.size() == 400);

        settle();
        Files.writeString(patch.resolve("300.toml"), "patched 300");
        com.ucm.Caches.forget(root.toFile());
        fullReads[0] = 0;
        java.util.Map<Integer, String> added =
                com.ucm.Caches.names("indextest", root, dirs, readAll, resolve);
        check("a new patch does not re-read the stock layer", fullReads[0] == 0);
        check("the new patch name shows", "patched 300".equals(added.get(300)));

        settle();
        Files.delete(patch.resolve("300.toml"));
        com.ucm.Caches.forget(root.toFile());
        fullReads[0] = 0;
        java.util.Map<Integer, String> deleted =
                com.ucm.Caches.names("indextest", root, dirs, readAll, resolve);
        check("a deleted patch does not re-read the stock layer", fullReads[0] == 0);
        check("the name falls back to the layer underneath", "stock 300".equals(deleted.get(300)));

        settle();
        Files.writeString(stock.resolve("401.toml"), "stock 401");
        com.ucm.Caches.forget(root.toFile());
        fullReads[0] = 0;
        java.util.Map<Integer, String> restocked =
                com.ucm.Caches.names("indextest", root, dirs, readAll, resolve);
        check("a change to the stock layer reads everything again", fullReads[0] == 1);
        check("and picks up what stock gained", "stock 401".equals(restocked.get(401)));
    }

    /** Past the one-second resolution the folder stamps are built from. */
    private static void settle() throws InterruptedException {
        Thread.sleep(1100);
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
