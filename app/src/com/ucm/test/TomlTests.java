package com.ucm.test;

import com.ucm.toml.CompInfo;
import com.ucm.toml.TomlFile;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/**
 * Headless checks for the ported TOML model. No test framework - run with:
 *
 * <p>java -cp out com.ucm.test.TomlTests [folderOfRealWidgets]
 *
 * <p>Pass a real interface folder and it round-trips every file in it, which is the check that
 * actually matters.
 */
public final class TomlTests {

    private static int passed = 0;
    private static final List<String> failures = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        parsesHeadersAndBlocks();
        roundTripsByteForByte();
        roundTripsFileWithNoPreamble();
        setRawReplacesInPlace();
        setRawInsertsMissingKey();
        setRawLeavesOtherBlocksAlone();
        readsGeometryAndKind();
        colourConversionRoundTrips();

        if (args.length > 0) roundTripRealFolder(new File(args[0]));

        System.out.println();
        System.out.println(passed + " passed, " + failures.size() + " failed");
        for (String f : failures) System.out.println("  FAIL  " + f);
        System.exit(failures.isEmpty() ? 0 : 1);
    }

    // --- the fixture -------------------------------------------------------

    private static final String SAMPLE =
            "# widget 924 - Loots Viewer\n"
                    + "version = 1\n"
                    + "\n"
                    + "[0]\n"
                    + "x = 0\n"
                    + "y = 0\n"
                    + "width = 512\n"
                    + "height = 334\n"
                    + "parent = -1\n"
                    + "[0.cs2]\n"
                    + "align_x = \"Min\"\n"
                    + "[0.cs2.Layer]\n"
                    + "scroll_height = 0\n"
                    + "\n"
                    + "[1]\n"
                    + "x = 12\n"
                    + "y = 8\n"
                    + "width = 100\n"
                    + "height = 20\n"
                    + "parent = 0\n"
                    + "[1.cs2]\n"
                    + "align_x = \"Center\"\n"
                    + "hidden = true\n"
                    + "[1.cs2.Text]\n"
                    + "text = \"Red dragon\"\n"
                    + "font = 495\n"
                    + "color = -1\n"
                    + "shadowed = true\n"
                    + "\n"
                    + "[2]\n"
                    + "x = 4\n"
                    + "y = 4\n"
                    + "width = 32\n"
                    + "height = 32\n"
                    + "parent = 0\n"
                    + "[2.cs2.Sprite]\n"
                    + "sprite = 4595\n"
                    + "tilling = false\n";

    // --- tests -------------------------------------------------------------

    private static void parsesHeadersAndBlocks() {
        TomlFile f = TomlFile.parse(SAMPLE);
        check("pre captured", f.pre.startsWith("# widget 924"));
        check("three blocks", f.blocks.size() == 3);
        check(
                "ids in order",
                f.blocks.get(0).id == 0 && f.blocks.get(1).id == 1 && f.blocks.get(2).id == 2);
        check(
                "sub-sections stay in their block",
                f.blocks.get(1).text.contains("[1.cs2.Text]")
                        && !f.blocks.get(0).text.contains("[1.cs2.Text]"));
    }

    private static void roundTripsByteForByte() {
        check("round-trip identical", TomlFile.parse(SAMPLE).serialize().equals(SAMPLE));
    }

    /**
     * Regression: js/toml.js appends "\n" to `pre` unconditionally, so a file that starts straight
     * at [0] gains a stray blank line the first time it is saved. Verified against all four repo
     * fixtures - simple.toml fails in the JS today and passes with the guard this port carries.
     */
    private static void roundTripsFileWithNoPreamble() {
        String noPre =
                "[0]\nx = 0\ny = 0\nwidth = 512\nheight = 334\nparent = -1\n"
                        + "[0.cs2.Layer]\nscroll_height = 0\n";
        TomlFile f = TomlFile.parse(noPre);
        check("no-preamble: pre is empty", f.pre.isEmpty());
        check("no-preamble: one block", f.blocks.size() == 1);
        check("no-preamble: round-trips with no stray newline", f.serialize().equals(noPre));

        String withPre = "# header\n\n[0]\nx = 0\n";
        TomlFile g = TomlFile.parse(withPre);
        check("with-preamble: pre preserved", g.pre.equals("# header\n\n"));
        check("with-preamble: round-trips", g.serialize().equals(withPre));
    }

    private static void setRawReplacesInPlace() {
        TomlFile f = TomlFile.parse(SAMPLE);
        TomlFile.Block b = f.block(1);
        b.text = TomlFile.setRaw(b.text, 1, "", "x", "40");
        check("x updated", "40".equals(TomlFile.getRaw(b.text, 1, "", "x")));
        check("neighbouring key untouched", "8".equals(TomlFile.getRaw(b.text, 1, "", "y")));
        check("only one x line", countOccurrences(b.text, "\nx = ") == 1);
        check("text section survives", b.text.contains("text = \"Red dragon\""));
    }

    private static void setRawInsertsMissingKey() {
        TomlFile f = TomlFile.parse(SAMPLE);
        TomlFile.Block b = f.block(2);
        check(
                "key absent to begin with",
                TomlFile.getRaw(b.text, 2, ".cs2.Sprite", "texture") == null);
        b.text = TomlFile.setRaw(b.text, 2, ".cs2.Sprite", "texture", "16384");
        check("key inserted", "16384".equals(TomlFile.getRaw(b.text, 2, ".cs2.Sprite", "texture")));
        check(
                "inserted right after the header",
                b.text.contains("[2.cs2.Sprite]\ntexture = 16384\n"));
    }

    private static void setRawLeavesOtherBlocksAlone() {
        TomlFile f = TomlFile.parse(SAMPLE);
        String before0 = f.block(0).text, before2 = f.block(2).text;
        TomlFile.Block b = f.block(1);
        b.text = TomlFile.setRaw(b.text, 1, ".cs2.Text", "text", "\"Bank of Gielinor\"");
        check("block 0 byte-identical", f.block(0).text.equals(before0));
        check("block 2 byte-identical", f.block(2).text.equals(before2));
        check("serialize still ends with block 2", f.serialize().endsWith("tilling = false\n"));
    }

    private static void readsGeometryAndKind() {
        TomlFile f = TomlFile.parse(SAMPLE);
        CompInfo root = CompInfo.of(f.block(0));
        check("root is a Layer", "Layer".equals(root.kind));
        check("root geometry", root.w == 512 && root.h == 334 && root.parent == -1);

        CompInfo label = CompInfo.of(f.block(1));
        check("text kind", "Text".equals(label.kind));
        check("text content", "Red dragon".equals(label.text));
        check("font read", label.font != null && label.font == 495);
        check("hidden flag", label.hidden);
        check("align read", "Center".equals(label.alignX));
        check("label string", label.label().contains("#1 Text"));
        // The Layers rows drop the kind: every row already carries its glyph
        // and its colour, so the word was the icon said twice.
        check("row label leaves the kind out", "#1  \"Red dragon\"".equals(label.rowLabel()));
        check("and detail is just what identifies it", "\"Red dragon\"".equals(label.detail()));

        CompInfo spr = CompInfo.of(f.block(2));
        check("sprite kind", "Sprite".equals(spr.kind));
        check("sprite id", spr.sprite != null && spr.sprite == 4595);
        check("tiling false", !spr.tiling);
        check("angle defaults to 0", spr.angle == 0);
        check("a sprite row shows its sprite id", "#2  4595".equals(spr.rowLabel()));
        check("a bare layer row is just its id", "#0".equals(root.rowLabel()));
        check("and has no detail to show", root.detail().isEmpty());
    }

    private static void colourConversionRoundTrips() {
        check("white to hex", "FFFFFF".equals(TomlFile.signedToHex(-1)));
        check("hex to signed", "-1".equals(TomlFile.hexToSignedText("FFFFFF")));
        check("mid colour", "CD914B".equals(TomlFile.signedToHex(Integer.parseInt("CD914B", 16))));
        String back = TomlFile.hexToSignedText("CD914B");
        check("signed round-trip", "CD914B".equals(TomlFile.signedToHex(Integer.parseInt(back))));
        unsignedColours();
    }

    /**
     * Parts of the dump write colours unsigned, past what an int holds. Four real widgets could not
     * be opened at all because of it, and any Rectangle with an opaque colour lost the colour
     * without complaining, so both the throwing and the silent path are checked.
     */
    private static void unsignedColours() {
        check(
                "an unsigned 32-bit colour narrows to the same bits",
                TomlFile.toInt("4286611584") != null
                        && TomlFile.toInt("4286611584").intValue() == (int) 4286611584L);
        check(
                "and gives the right rgb once masked",
                (TomlFile.toInt("4286611584") & 0xFFFFFF) == (int) (4286611584L & 0xFFFFFF));
        check("ordinary signed values are untouched", TomlFile.toInt("-8355712") == -8355712);
        check("the top of the unsigned range still parses", TomlFile.toInt("4294967295") == -1);
        check("past 32 bits is refused rather than wrapped", TomlFile.toInt("4294967296") == null);
        check("nonsense is still null", TomlFile.toInt("not a number") == null);

        String block =
                "[3]\nx = 0\ny = 0\nwidth = 8\nheight = 8\nparent = -1\n"
                        + "\n[3.cs2.Rectangle]\ncolor = 4286611584\nfill = true\nopacity = 0\n";
        check(
                "a component keeps an unsigned colour instead of dropping it",
                TomlFile.getInt(block, 3, ".cs2.Rectangle", "color") != null);
    }

    private static void roundTripRealFolder(File dir) throws Exception {
        File[] files = dir.listFiles((d, n) -> n.toLowerCase().endsWith(".toml"));
        if (files == null || files.length == 0) {
            System.out.println("no .toml files in " + dir);
            return;
        }
        int bad = 0;
        for (File f : files) {
            String text = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            if (!TomlFile.parse(text).serialize().equals(text)) {
                bad++;
                System.out.println("  differs: " + f.getName());
            }
        }
        check("all " + files.length + " real widgets round-trip", bad == 0);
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

    private static int countOccurrences(String haystack, String needle) {
        int n = 0, i = 0;
        while ((i = haystack.indexOf(needle, i)) != -1) {
            n++;
            i += needle.length();
        }
        return n;
    }
}
