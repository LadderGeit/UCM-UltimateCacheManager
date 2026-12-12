package com.ucm.test;

import com.ucm.toml.EditSession;
import com.ucm.toml.InterfaceLayers;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/**
 * Layer resolution for the Interface Editor.
 *
 * <p>Two things here are silent when wrong. Picking the losing layer shows the stock widget while
 * the game loads a patched one - it looks fine and is not. And writing to {@code 0_jagex} corrupts
 * the layer every patch is defined against, which no amount of deleting patches undoes.
 *
 * <p>Run: java -cp out com.ucm.test.LayerTests [&lt;cache toml root&gt;]
 */
public final class LayerTests {

    private static int passed = 0;
    private static final List<String> failures = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        File sandbox = Files.createTempDirectory("ucm-layers").toFile();
        try {
            fixtures(sandbox);
        } finally {
            deleteTree(sandbox);
        }
        File guard = Files.createTempDirectory("ucm-replace").toFile();
        try {
            savingOverAnExistingPatchAsks(guard);
        } finally {
            deleteTree(guard);
        }

        if (args.length > 0) realCache(new File(args[0]));
        else System.out.println("  (no cache path given - skipped the real-cache checks)");

        System.out.println();
        System.out.println(passed + " passed, " + failures.size() + " failed");
        for (String f : failures) System.out.println("  FAIL  " + f);
        System.exit(failures.isEmpty() ? 0 : 1);
    }

    /**
     * Opening a stock widget when a patch already exists must not overwrite it without asking.
     *
     * <p>The Vanilla picker made this reachable: it opens {@code 0_jagex} directly, so a widget you
     * have already customised can be on screen as the stock version while the save target is your
     * patch. Saving replaces work that is nowhere on screen, which is the worst shape a data loss
     * can take - {@code wouldReplace} is what the editor asks before it happens.
     */
    private static void savingOverAnExistingPatchAsks(File root) throws Exception {
        write(root, "0_jagex/interface/7.toml", "id = 7\nname = \"stock\"\n");
        write(root, "1_patches/interface/7.toml", "id = 7\nname = \"my patch\"\n");
        write(root, "0_jagex/interface/8.toml", "id = 8\nname = \"stock only\"\n");
        InterfaceLayers layers = InterfaceLayers.of(root);

        // Opened from the stock layer, with a patch already sitting there.
        EditSession stock =
                EditSession.open(layers.fileIn("0_jagex", "7.toml"), layers.targetFor("7.toml"));
        check("saving a stock copy over an existing patch asks first", stock.wouldReplace());
        check("and it is not reported as an edit made behind our back", !stock.changedOnDisk());

        // The patch itself: writing back over your own file is the normal case.
        EditSession patch = EditSession.open(layers.fileFor("7.toml"), layers.targetFor("7.toml"));
        check("saving the patch over itself does not ask", !patch.wouldReplace());

        // A stock widget with no patch yet: saving creates one, nothing is lost.
        EditSession fresh = EditSession.open(layers.fileFor("8.toml"), layers.targetFor("8.toml"));
        check("creating a first patch does not ask", !fresh.wouldReplace());

        // And once written, the target is ours and the question stops.
        fresh.save();
        check("after writing it, saving again does not ask", !fresh.wouldReplace());
    }

    private static void fixtures(File root) throws Exception {
        write(root, "0_jagex/interface/1.toml", "id = 1\nname = \"stock one\"\n");
        write(root, "0_jagex/interface/9.toml", "id = 9\nname = \"stock nine\"\n");
        write(root, "0_jagex/interface/100.toml", "id = 100\nname = \"stock hundred\"\n");
        write(root, "1_patches/interface/9.toml", "id = 9\nname = \"patched nine\"\n");
        write(root, "1_patches/interface/500.toml", "id = 500\nname = \"only mine\"\n");

        InterfaceLayers layers = InterfaceLayers.of(root);
        check("a cache root is recognised", layers != null);
        if (layers == null) return;

        check("both layers are found", layers.layerNames().equals(List.of("0_jagex", "1_patches")));
        check(
                "the list is the union, not one folder",
                layers.widgetNames().equals(List.of("1.toml", "9.toml", "100.toml", "500.toml")));
        check(
                "numeric order, so 9 comes before 100",
                layers.widgetNames().indexOf("9.toml") < layers.widgetNames().indexOf("100.toml"));

        check("an unpatched widget comes from stock", "0_jagex".equals(layers.layerOf("1.toml")));
        check(
                "a patched widget comes from the patch layer",
                "1_patches".equals(layers.layerOf("9.toml")));
        check(
                "a widget only the patch layer has is present",
                "1_patches".equals(layers.layerOf("500.toml")));
        check(
                "the winning file is the patched one",
                read(layers.fileFor("9.toml")).contains("patched nine"));

        // The rule that protects the stock layer.
        check(
                "edits to a stock widget target the patch layer",
                layers.targetFor("1.toml").getPath().contains("1_patches")
                        && layers.wouldCreatePatch("1.toml"));
        check(
                "edits to an already-patched widget stay in place",
                !layers.wouldCreatePatch("9.toml"));

        // And that the session honours it, rather than just reporting it.
        EditSession s = EditSession.open(layers.fileFor("1.toml"), layers.targetFor("1.toml"));
        s.markDirty();
        s.save();
        File stock = new File(root, "0_jagex/interface/1.toml");
        File patch = new File(root, "1_patches/interface/1.toml");
        check("saving a stock widget wrote a patch", patch.isFile());
        check(
                "and left the stock file untouched",
                read(stock).contains("stock one") && !read(stock).contains("patched"));
        check("the patch has the content that was edited", read(patch).contains("stock one"));

        // Either kind of folder resolves to the same root.
        InterfaceLayers fromLayer = InterfaceLayers.of(new File(root, "1_patches/interface"));
        check(
                "pointing at a layer folder still resolves the whole cache",
                fromLayer != null && fromLayer.widgetNames().size() == 4);
        InterfaceLayers fromStock = InterfaceLayers.of(new File(root, "0_jagex/interface"));
        check(
                "pointing at the stock folder resolves it too",
                fromStock != null && fromStock.widgetNames().size() == 4);

        check(
                "a plain folder of tomls is not mistaken for a cache",
                InterfaceLayers.of(new File(root, "1_patches")) == null);
    }

    /**
     * Against the real dump, where the numbers are the point: the union must be bigger than either
     * layer alone, or the layering is doing nothing.
     */
    private static void realCache(File root) {
        InterfaceLayers layers = InterfaceLayers.of(root);
        if (layers == null) {
            System.out.println("  (no 0_jagex/interface under " + root + ")");
            return;
        }
        int stock = count(new File(root, "0_jagex/interface"));
        int union = layers.widgetNames().size();
        int patched = 0, newOnly = 0;
        for (String name : layers.widgetNames()) {
            if ("0_jagex".equals(layers.layerOf(name))) continue;
            if (new File(root, "0_jagex/interface/" + name).isFile()) patched++;
            else newOnly++;
        }
        check(
                "the union is larger than the stock layer alone (" + union + " vs " + stock + ")",
                union > stock);
        check("patched widgets resolve to the patch layer (" + patched + " of them)", patched > 0);
        check("widgets that exist only as patches are included (" + newOnly + ")", newOnly > 0);
        check(
                "every widget resolves to a file that exists",
                layers.widgetNames().stream().allMatch(n -> layers.fileFor(n).isFile()));
        check(
                "nothing would ever be written into 0_jagex",
                layers.widgetNames().stream()
                        .noneMatch(n -> layers.targetFor(n).getPath().contains("0_jagex")));
    }

    private static int count(File dir) {
        String[] f = dir.list((d, n) -> n.endsWith(".toml"));
        return f == null ? 0 : f.length;
    }

    private static String read(File f) throws Exception {
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    private static void write(File root, String rel, String text) throws Exception {
        File f = new File(root, rel);
        f.getParentFile().mkdirs();
        Files.write(f.toPath(), text.getBytes(StandardCharsets.UTF_8));
    }

    private static void deleteTree(File dir) {
        File[] kids = dir.listFiles();
        if (kids != null)
            for (File k : kids) {
                if (k.isDirectory()) deleteTree(k);
                else k.delete();
            }
        dir.delete();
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
