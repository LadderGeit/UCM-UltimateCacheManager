package com.ucm.test;

import com.ucm.toml.Clipboard;
import com.ucm.toml.CompInfo;
import com.ucm.toml.Components;
import com.ucm.toml.Layout;
import com.ucm.toml.Naming;
import com.ucm.toml.Reorder;
import com.ucm.toml.TomlFile;
import com.ucm.toml.WidgetTemplates;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Headless checks for component names and the clipboard. Run with:
 *
 * <p>java -cp out com.ucm.test.NamingClipboardTests [folderOfRealWidgets]
 *
 * <p>Names live in the file as TOML comments, so the things that matter are that they survive the
 * id-rewriting operations and that adding one changes nothing else in the file.
 */
public final class NamingClipboardTests {

    private static int passed = 0;
    private static final List<String> failures = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        namesRoundTrip();
        nameSurvivesRenumber();
        nameSurvivesSwapIds();
        clearingRemovesTheComment();
        escapesQuotes();
        copyTakesWholeSubtrees();
        pasteGivesFreshIds();
        pasteBetweenWidgets();
        theWireFormCarriesEverythingTheSnippetDid();
        onlyOurOwnClipboardTextIsAccepted();
        pastedComponentsKeepTheirPlaceOnScreen();
        File real = TestArgs.folder(args);
        if (real != null) {
            namingLeavesRealWidgetsOtherwiseIntact(real);
            theWireFormSurvivesRealWidgets(real);
            pasteKeepsItsPlaceAcrossRealWidgets(real);
        }

        System.out.println();
        System.out.println(passed + " passed, " + failures.size() + " failed");
        for (String f : failures) System.out.println("  FAILED: " + f);
        if (!failures.isEmpty()) System.exit(1);
    }

    /** Root #0 containing layer #1, which contains sprite #2. */
    private static TomlFile fixture() {
        String t =
                WidgetTemplates.blankRoot(900)
                        + "\n[1]\nx = 10\ny = 10\nwidth = 100\nheight = 100\n"
                        + "content = 0\nparent = 0\n"
                        + "\n[1.cs2]\nalign_x = \"Min\"\nalign_y = \"Min\"\n"
                        + "align_width = \"Abs\"\nalign_height = \"Abs\"\nactions = []\n"
                        + "\n[1.cs2.Layer]\nscroll_width = 0\nscroll_height = 0\n"
                        + "no_click_through = false\n"
                        + "\n[2]\nx = 5\ny = 5\nwidth = 20\nheight = 20\n"
                        + "content = 0\nparent = 1\n"
                        + "\n[2.cs2]\nalign_x = \"Min\"\nalign_y = \"Min\"\n"
                        + "align_width = \"Abs\"\nalign_height = \"Abs\"\nactions = []\n"
                        + "\n[2.cs2.Sprite]\nsprite = 297\ntexture = 0\ntilling = false\n"
                        + "opacity = 0\nborder_kind = 0\nshadow_color = 0\n"
                        + "flipped_vertically = false\nflipped_horizontally = false\n";
        return TomlFile.parse(t);
    }

    private static void namesRoundTrip() {
        TomlFile f = fixture();
        TomlFile.Block b = f.block(1);
        b.text = Naming.setName(b.text, 1, "Search box");
        check("name: reads back", "Search box".equals(Naming.nameOf(b.text)));
        check(
                "name: reaches CompInfo",
                "Search box".equals(Layout.byId(Layout.comps(f)).get(1).name));
        // The name must not disturb the values around it.
        check(
                "name: geometry untouched",
                Integer.valueOf(10).equals(TomlFile.getInt(b.text, 1, "", "x")));
    }

    private static void nameSurvivesRenumber() {
        TomlFile f = fixture();
        TomlFile.Block b = f.block(2);
        b.text = Naming.setName(b.text, 2, "Item slot");
        // Force a renumber by moving the sprite out to the top level.
        com.ucm.toml.Reparent.Result r = com.ucm.toml.Reparent.apply(f, List.of(2), -1);
        Integer now = r.map.get(2);
        check(
                "name: survives renumberCanonical",
                "Item slot".equals(Naming.nameOf(f.block(now).text)));
    }

    private static void nameSurvivesSwapIds() {
        TomlFile f = fixture();
        f.block(1).text = Naming.setName(f.block(1).text, 1, "Panel");
        Reorder.swapIds(f, 1, 2);
        // #1's content is now under id 2, and the name has to have gone with it.
        check("name: follows a swap", "Panel".equals(Naming.nameOf(f.block(2).text)));
        check("name: does not leak onto the other block", Naming.nameOf(f.block(1).text) == null);
    }

    private static void clearingRemovesTheComment() {
        TomlFile f = fixture();
        String before = f.block(1).text;
        String named = Naming.setName(before, 1, "Temp");
        String cleared = Naming.setName(named, 1, "");
        check("name: clearing removes the comment", !cleared.contains("# name"));
        check("name: clearing restores the block", cleared.equals(before));
    }

    private static void escapesQuotes() {
        TomlFile f = fixture();
        String named = Naming.setName(f.block(1).text, 1, "the \"big\" panel");
        check("name: quotes survive", "the \"big\" panel".equals(Naming.nameOf(named)));
    }

    private static void copyTakesWholeSubtrees() {
        TomlFile f = fixture();
        // Copying the layer must bring the sprite inside it.
        Clipboard.Snippet s = Clipboard.copy(f, List.of(1));
        check("copy: takes the subtree", s.size() == 2);
        check("copy: one root", s.roots.size() == 1 && s.roots.get(0) == 1);
        check("copy: leaves the source alone", f.blocks.size() == 3);
    }

    private static void pasteGivesFreshIds() {
        TomlFile f = fixture();
        Clipboard.Snippet s = Clipboard.copy(f, List.of(1));
        Components.Result r = Clipboard.paste(f, s, 0);
        check("paste: added both components", f.blocks.size() == 5);
        check("paste: reports what it added", r.ids.size() == 2);

        // The pasted layer must own the pasted sprite, not the original one.
        Map<Integer, CompInfo> byId = Layout.byId(Layout.comps(f));
        int childrenOfOriginal = 0;
        for (CompInfo i : byId.values())
            if (i.parent != null && i.parent == 1) childrenOfOriginal++;
        check("paste: original layer still has exactly one child", childrenOfOriginal == 1);
    }

    private static void pasteBetweenWidgets() {
        TomlFile from = fixture();
        TomlFile to = TomlFile.parse(WidgetTemplates.blankRoot(901));
        Clipboard.Snippet s = Clipboard.copy(from, List.of(1));
        Components.Result r = Clipboard.paste(to, s, 0);
        check("paste across widgets: components arrived", to.blocks.size() == 3);
        check("paste across widgets: ids reported", r.ids.size() == 2);
        Map<Integer, CompInfo> byId = Layout.byId(Layout.comps(to));
        boolean parented = true;
        for (Integer id : r.ids) {
            CompInfo i = byId.get(id);
            if (i == null || i.parent == null || i.parent < 0) parented = false;
        }
        check("paste across widgets: everything has a parent", parented);
    }

    /** Absolute canvas-space geometry for every component in a widget. */
    private static Map<Integer, Layout.Geo> absolute(TomlFile file) {
        List<CompInfo> infos = Layout.comps(file);
        Map<Integer, CompInfo> byId = Layout.byId(infos);
        Layout.CanvasSize cs = Layout.canvasSizeFor(infos, byId, null, null);
        return Layout.absoluteGeo(infos, byId, Layout.layoutAll(infos, byId, cs.w, cs.h));
    }

    /**
     * A pasted component must land where it was, whichever layer receives it.
     *
     * <p>x and y are relative to the parent, so pasting into a layer with a different origin used
     * to shift everything by the difference between the two. On real widgets that reached 355px -
     * far enough to push a component clean outside its new parent, where it is clipped and simply
     * never seen. The symptom is not "the paste dropped some of them"; they all arrive, and most of
     * them arrive off-screen.
     */
    private static void pastedComponentsKeepTheirPlaceOnScreen() {
        TomlFile from = fixture();
        Map<Integer, Layout.Geo> was = absolute(from);
        Clipboard.Snippet snippet = Clipboard.copy(from, List.of(2));
        check("a copy records where its roots were", !snippet.origins.isEmpty());

        // Into the root, rather than back into the layer it came from.
        TomlFile to = TomlFile.parse(from.serialize());
        Components.Result r = Clipboard.paste(to, snippet, 0);
        Map<Integer, Layout.Geo> now = absolute(to);
        Layout.Geo before = was.get(2), after = r.ids.isEmpty() ? null : now.get(r.ids.get(0));
        check(
                "pasting into a different layer keeps the position"
                        + (before == null || after == null
                                ? " (no geometry)"
                                : " (" + before.x + "," + before.y + " -> " + after.x + ","
                                        + after.y + ")"),
                before != null && after != null && before.x == after.x && before.y == after.y);
    }

    /**
     * The same, over whatever real widgets are to hand, into every layer each one has - because a
     * fixture has one parent and real widgets nest several deep with mixed alignment modes.
     */
    private static void pasteKeepsItsPlaceAcrossRealWidgets(File dir) throws Exception {
        File[] files = dir.listFiles((d, n) -> n.toLowerCase().endsWith(".toml"));
        if (files == null || files.length == 0) return;
        java.util.Arrays.sort(files);

        int pastes = 0, wrong = 0, worst = 0;
        for (File f : files) {
            if (pastes > 400) break;
            TomlFile file;
            try {
                file = TomlFile.parse(Files.readString(f.toPath()));
            } catch (Exception e) {
                continue;
            }
            List<CompInfo> infos = Layout.comps(file);
            if (infos.size() < 4) continue;
            Map<Integer, Layout.Geo> was = absolute(file);

            List<Integer> layers = new ArrayList<>();
            for (CompInfo i : infos) if ("Layer".equals(i.kind)) layers.add(i.id);
            if (layers.isEmpty()) continue;

            for (CompInfo subject : infos) {
                if ("Layer".equals(subject.kind)) continue; // keep it quick
                Layout.Geo before = was.get(subject.id);
                if (before == null) continue;

                // Through the wire form, so the origins are proved to survive
                // the trip a second instance's clipboard would put them through.
                Clipboard.Snippet snippet =
                        Clipboard.fromText(
                                Clipboard.toText(Clipboard.copy(file, List.of(subject.id))));
                if (snippet == null) {
                    wrong++;
                    continue;
                }

                for (Integer into : layers.subList(0, Math.min(3, layers.size()))) {
                    TomlFile target = TomlFile.parse(file.serialize());
                    Components.Result r = Clipboard.paste(target, snippet, into);
                    if (r.ids.isEmpty()) continue;
                    Layout.Geo after = absolute(target).get(r.ids.get(0));
                    if (after == null) continue;
                    pastes++;
                    int drift = Math.abs(after.x - before.x) + Math.abs(after.y - before.y);
                    worst = Math.max(worst, drift);
                    if (drift != 0) wrong++;
                }
                if (pastes > 400) break;
            }
        }
        check(
                "pasted components keep their place across "
                        + pastes
                        + " real pastes (worst drift "
                        + worst
                        + "px, "
                        + wrong
                        + " wrong)",
                pastes > 100 && wrong == 0);
    }

    /**
     * A snippet written to text and read back must paste identically.
     *
     * <p>This is what lets two instances of the app share a copy: the system clipboard carries
     * text, so anything the in-memory snippet knows that the text does not know is lost the moment
     * a second process is involved. The check is not "the fields look similar" but "pasting either
     * one produces the same file, byte for byte".
     */
    private static void theWireFormCarriesEverythingTheSnippetDid() {
        TomlFile from = fixture();
        Clipboard.Snippet direct = Clipboard.copy(from, List.of(1));
        Clipboard.Snippet revived = Clipboard.fromText(Clipboard.toText(direct));

        check("a serialised snippet parses back", revived != null);
        if (revived == null) return;
        check(
                "the wire form keeps every block (" + revived.size() + " of " + direct.size() + ")",
                revived.size() == direct.size());
        check(
                "the wire form works out the same roots",
                new java.util.LinkedHashSet<>(revived.roots)
                        .equals(new java.util.LinkedHashSet<>(direct.roots)));

        TomlFile viaMemory = TomlFile.parse(WidgetTemplates.blankRoot(901));
        TomlFile viaWire = TomlFile.parse(WidgetTemplates.blankRoot(901));
        Clipboard.paste(viaMemory, direct, 0);
        Clipboard.paste(viaWire, revived, 0);
        check(
                "pasting either one produces the same widget",
                viaMemory.serialize().equals(viaWire.serialize()));
    }

    /**
     * The system clipboard is shared with every other application, so most of what is on it is not
     * ours. Anything without the marker has to be refused rather than parsed as TOML and pasted as
     * components.
     */
    private static void onlyOurOwnClipboardTextIsAccepted() {
        String[] notOurs = {
            null,
            "",
            "   ",
            "hello world",
            "[0]\ntype = \"layer\"\n", // real TOML, but nobody copied it from us
            "# ucm-clipboard v0\n[0]\n"
        }; // a version we do not speak
        int wrong = 0;
        for (String text : notOurs) if (Clipboard.fromText(text) != null) wrong++;
        check(
                "text that is not one of our snippets is refused (" + wrong + " got through)",
                wrong == 0);

        // And the marker alone is not enough - there has to be something in it.
        check("an empty snippet is refused", Clipboard.fromText(Clipboard.MARKER + "\n") == null);
    }

    /**
     * The same round trip over whatever real widgets are to hand, because the fixture is three
     * components and real ones have parent chains, names, comments and blank lines the fixture does
     * not.
     */
    private static void theWireFormSurvivesRealWidgets(File dir) throws Exception {
        File[] files = dir.listFiles((d, n) -> n.toLowerCase().endsWith(".toml"));
        if (files == null || files.length == 0) return;
        java.util.Arrays.sort(files);

        int tried = 0, bad = 0, blocks = 0;
        for (File f : files) {
            if (tried >= 60) break;
            TomlFile file;
            try {
                file = TomlFile.parse(Files.readString(f.toPath()));
            } catch (Exception e) {
                continue;
            }
            List<CompInfo> infos = Layout.comps(file);
            if (infos.size() < 2) continue;
            tried++;

            // Every top-level component, so layers with children are included.
            for (CompInfo i : infos) {
                if (i.parent != null && i.parent >= 0) continue;
                Clipboard.Snippet direct = Clipboard.copy(file, List.of(i.id));
                if (direct.isEmpty()) continue;
                Clipboard.Snippet revived = Clipboard.fromText(Clipboard.toText(direct));
                blocks += direct.size();

                TomlFile a = TomlFile.parse(WidgetTemplates.blankRoot(901));
                TomlFile b = TomlFile.parse(WidgetTemplates.blankRoot(901));
                Clipboard.paste(a, direct, 0);
                if (revived == null) {
                    bad++;
                    continue;
                }
                Clipboard.paste(b, revived, 0);
                if (!a.serialize().equals(b.serialize())) bad++;
            }
        }
        check(
                "the wire form round-trips across "
                        + tried
                        + " real widgets ("
                        + blocks
                        + " blocks, "
                        + bad
                        + " mismatched)",
                tried > 5 && bad == 0);
    }

    /**
     * Naming a component must change only the one comment line: everything else in the file has to
     * come back byte-identical.
     */
    private static void namingLeavesRealWidgetsOtherwiseIntact(File dir) throws Exception {
        File[] files = dir.listFiles((d, n) -> n.toLowerCase().endsWith(".toml"));
        if (files == null || files.length == 0) {
            check("real widgets: found some in " + dir, false);
            return;
        }
        int tried = 0, bad = 0;
        for (File file : files) {
            String original = Files.readString(file.toPath());
            TomlFile f = TomlFile.parse(original);
            if (f.blocks.isEmpty()) continue;
            tried++;
            TomlFile.Block b = f.blocks.get(f.blocks.size() - 1);
            // The block may already carry a name, so the property is "put back
            // what was there", not "clear". Clearing a block that started with
            // a name is a change, not a failed round trip.
            String before = Naming.nameOf(b.text);
            String named = Naming.setName(b.text, b.id, "Test name");
            if (!"Test name".equals(Naming.nameOf(named))) {
                bad++;
                continue;
            }
            if (!Naming.setName(named, b.id, before).equals(b.text)) bad++;
        }
        check("naming round-trips cleanly in all " + tried + " real widgets", bad == 0);
    }

    // --- harness -----------------------------------------------------------

    private static void check(String name, boolean ok) {
        if (ok) {
            passed++;
            System.out.println("  ok    " + name);
        } else {
            failures.add(name);
            System.out.println("  FAIL  " + name);
        }
    }
}
