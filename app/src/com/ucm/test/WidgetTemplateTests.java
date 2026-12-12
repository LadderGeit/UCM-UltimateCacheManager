package com.ucm.test;

import com.ucm.toml.TomlFile;
import com.ucm.toml.WidgetTemplates;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/**
 * Headless checks for the new-widget templates. No test framework - run with:
 *
 * <p>java -cp out com.ucm.test.WidgetTemplateTests [folderOfRealWidgets]
 *
 * <p>Pass a real interface folder and it duplicates every widget in it, which is the check that
 * actually matters: a duplicate must differ from its source by exactly one line.
 */
public final class WidgetTemplateTests {

    private static int passed = 0;
    private static final List<String> failures = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        blankRootParses();
        tabPanelHasNoRootLayer();
        duplicateRewritesOnlyTheRootLine();
        duplicatePreservesComponentIds();
        duplicateAddsRootWhenMissing();
        frameFrom855StopsAt13();
        File real = TestArgs.folder(args);
        if (real != null) duplicatesEveryRealWidget(real);

        System.out.println();
        System.out.println(passed + " passed, " + failures.size() + " failed");
        for (String f : failures) System.out.println("  FAILED: " + f);
        if (!failures.isEmpty()) System.exit(1);
    }

    private static void blankRootParses() {
        TomlFile f = TomlFile.parse(WidgetTemplates.blankRoot(940));
        check("blank root: one component", f.blocks.size() == 1);
        check("blank root: names the widget", f.pre.contains("root = 940"));
        check(
                "blank root: #0 is a layer",
                TomlFile.hasSection(f.blocks.get(0).text, 0, ".cs2.Layer"));
    }

    private static void tabPanelHasNoRootLayer() {
        TomlFile f = TomlFile.parse(WidgetTemplates.tabPanel(941, 4595));
        check("tab panel: two components", f.blocks.size() == 2);
        // The defining property: pieces sit at parent -1 with no root layer.
        Integer parent = TomlFile.getInt(f.blocks.get(0).text, 0, "", "parent");
        check("tab panel: #0 at parent -1", parent != null && parent == -1);
        check(
                "tab panel: #0 is the sprite",
                TomlFile.hasSection(f.blocks.get(0).text, 0, ".cs2.Sprite"));
        Integer sprite = TomlFile.getInt(f.blocks.get(0).text, 0, ".cs2.Sprite", "sprite");
        check("tab panel: honours the sprite id", sprite != null && sprite == 4595);
    }

    private static void duplicateRewritesOnlyTheRootLine() {
        String src = WidgetTemplates.blankRoot(1138);
        String dup = WidgetTemplates.duplicate(src, 1141);
        check("duplicate: new root", dup.contains("root = 1141"));
        check("duplicate: old root gone", !dup.contains("root = 1138"));
        check("duplicate: body identical", body(src).equals(body(dup)));
    }

    private static void duplicatePreservesComponentIds() {
        String src = WidgetTemplates.tabPanel(900, 4595);
        TomlFile a = TomlFile.parse(src);
        TomlFile b = TomlFile.parse(WidgetTemplates.duplicate(src, 901));
        boolean same = a.blocks.size() == b.blocks.size();
        for (int i = 0; same && i < a.blocks.size(); i++) {
            same = a.blocks.get(i).id == b.blocks.get(i).id;
        }
        // Server handlers address components by number, so a duplicate that
        // renumbered them would silently break every wired widget.
        check("duplicate: component ids untouched", same);
    }

    private static void duplicateAddsRootWhenMissing() {
        String dup = WidgetTemplates.duplicate("[0]\nx = 0\n", 942);
        check("duplicate: adds a missing root line", dup.startsWith("root = 942\n"));
        check("duplicate: keeps the body", dup.contains("[0]\nx = 0"));
    }

    private static void frameFrom855StopsAt13() {
        StringBuilder src = new StringBuilder("root = 855\n");
        for (int i = 0; i <= 20; i++) {
            src.append("\n[").append(i).append("]\nx = 0\ny = 0\n");
            if (i == 12) src.append("\n[12.cs2.Text]\ntext = \"Bank of Gielinor\"\n");
        }
        String out = WidgetTemplates.frameFrom855(src.toString(), 943);
        TomlFile f = TomlFile.parse(out);
        check("855 frame: keeps #0-#13 only", f.blocks.size() == 14);
        check("855 frame: names the new widget", f.pre.contains("root = 943"));
        check(
                "855 frame: retitled",
                out.contains("New Interface") && !out.contains("Bank of Gielinor"));
    }

    private static void duplicatesEveryRealWidget(File dir) throws Exception {
        File[] files = dir.listFiles((d, n) -> n.toLowerCase().endsWith(".toml"));
        if (files == null || files.length == 0) {
            check("real widgets: found some in " + dir, false);
            return;
        }
        int bad = 0;
        for (File f : files) {
            String src = Files.readString(f.toPath());
            String dup = WidgetTemplates.duplicate(src, 9999);
            if (!body(src).equals(body(dup))) {
                bad++;
                continue;
            }
            if (!dup.contains("root = 9999")) bad++;
        }
        check("all " + files.length + " real widgets duplicate cleanly", bad == 0);
    }

    // --- harness -----------------------------------------------------------

    /** Everything after the root line, which is the part a duplicate must not touch. */
    private static String body(String toml) {
        return toml.replaceFirst("(?m)^root\\s*=\\s*\\d+\\s*\\n?", "");
    }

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
