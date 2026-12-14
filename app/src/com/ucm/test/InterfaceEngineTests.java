package com.ucm.test;

import com.ucm.engine.Json;
import com.ucm.render.ScriptDrawings;
import com.ucm.toml.Layout;
import com.ucm.toml.Listeners;
import com.ucm.toml.WidgetTemplates;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * The Interface Editor's engine side, spoken to the way the shell speaks to it, against a layered
 * cache this suite makes and throws away.
 *
 * <p>Like {@link ItemEngineTests} it saves, so it runs the engine with a preferences node and a
 * home folder of its own, both removed at the end.
 *
 * <p>Two of these hold the engine to something the Swing editor gets wrong:
 *
 * <ul>
 *   <li>A drag of a component measured from the right moves it the way the pointer went. The Swing
 *       canvas added the pixels to the stored number, which for {@code Max} is a distance from the
 *       right edge - so it went the other way.
 *   <li>A reorder that cannot move anything leaves the edit before it alone. The Swing editor
 *       backed out with {@code EditSession.undo}, which skips the snapshot it had just taken and
 *       restores the one below it.
 * </ul>
 */
public final class InterfaceEngineTests {

    private static int passed;
    private static final List<String> failures = new ArrayList<>();
    private static int nextId = 1;

    /** A check that says what it got when it fails. */
    private static void same(String what, Object expected, Object actual) {
        check(
                what
                        + (java.util.Objects.equals(expected, actual)
                                ? ""
                                : " - expected " + expected + ", got " + actual),
                java.util.Objects.equals(expected, actual));
    }

    @SuppressWarnings("unchecked")
    private static String summary(Map<String, Object> doc) {
        StringBuilder sb = new StringBuilder();
        for (Object o : Json.list(doc, "comps")) {
            Map<String, Object> c = (Map<String, Object>) o;
            sb.append("#")
                    .append(c.get("id"))
                    .append(" ")
                    .append(c.get("kind"))
                    .append("<")
                    .append(c.get("parent"))
                    .append("> ");
        }
        return sb.toString();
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

    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("ucm-iface");
        Path toml = dir.resolve("data/cache/toml");
        Path stock = toml.resolve("0_jagex/interface");
        Files.createDirectories(stock);
        Files.createDirectories(toml.resolve("1_patches/interface"));
        Files.writeString(stock.resolve("100.toml"), WidgetTemplates.blankRoot(100));
        String node = "ucm-iface-test-" + ProcessHandle.current().pid();

        String javaExe = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        ProcessBuilder pb =
                new ProcessBuilder(
                        javaExe,
                        "-Djava.awt.headless=true",
                        "-Ducm.prefs.node=" + node,
                        "-Duser.home=" + dir.resolve("home"),
                        "-cp",
                        System.getProperty("java.class.path"),
                        "com.ucm.engine.Engine");
        pb.redirectError(ProcessBuilder.Redirect.DISCARD);
        Process engine = pb.start();
        BufferedReader from =
                new BufferedReader(
                        new InputStreamReader(engine.getInputStream(), StandardCharsets.UTF_8));
        BufferedWriter to =
                new BufferedWriter(
                        new OutputStreamWriter(engine.getOutputStream(), StandardCharsets.UTF_8));
        try {
            from.readLine(); // ready
            run(from, to, toml);
        } finally {
            to.close();
            engine.waitFor(10, TimeUnit.SECONDS);
            java.util.prefs.Preferences.userRoot().node(node).removeNode();
            try (Stream<Path> all = Files.walk(dir)) {
                all.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }

        System.out.println();
        System.out.println(passed + " passed, " + failures.size() + " failed");
        for (String f : failures) System.out.println("  FAILED: " + f);
        if (!failures.isEmpty()) System.exit(1);
    }

    @SuppressWarnings("unchecked")
    private static void run(BufferedReader from, BufferedWriter to, Path toml) throws Exception {
        Map<String, Object> settings = result(ask(from, to, "settings.get", Map.of()));
        settings.put("cache", toml.toString());
        settings.putIfAbsent("worlds", List.of());
        settings.put("overrides", Map.of("interfaces", toml.toString()));
        ask(from, to, "settings.save", settings);

        Map<String, Object> st = result(ask(from, to, "iface.state", Map.of()));
        check("a layered cache is recognised", Boolean.TRUE.equals(st.get("layered")));
        check(
                "a stock widget is listed as vanilla, not custom",
                Json.list(st, "vanilla").contains("100.toml") && Json.list(st, "custom").isEmpty());

        Map<String, Object> doc =
                result(ask(from, to, "iface.open", Map.of("name", "100.toml", "vanilla", true)));
        check(
                "opening a stock widget says saving creates a patch",
                String.valueOf(doc.get("note")).contains("creates a patch"));
        check(
                "the root layer sizes the artboard",
                num(Json.obj(doc, "canvas"), "w") == Layout.SCREEN_W
                        && num(Json.obj(doc, "canvas"), "h") == Layout.SCREEN_H);

        Map<String, Object> r = edit(from, to, doc, Map.of("op", "add", "kind", "rectangle"));
        doc = Json.obj(r, "document");
        int rect = (int) num(Json.list(r, "select").get(0));
        check("adding a rectangle selects it", Json.list(doc, "comps").size() == 2 && rect == 1);

        // Measured from the right: switching the mode must not move it, and a
        // drag to the right must move it right.
        List<Object> before = abs(doc, rect);
        doc =
                Json.obj(
                        edit(
                                from,
                                to,
                                doc,
                                Map.of(
                                        "op",
                                        "mode",
                                        "id",
                                        rect,
                                        "alignKey",
                                        "align_x",
                                        "geomKey",
                                        "x",
                                        "mode",
                                        "Max")),
                        "document");
        check("changing a position mode does not move anything", before.equals(abs(doc, rect)));
        doc =
                Json.obj(
                        edit(
                                from,
                                to,
                                doc,
                                Map.of("op", "move", "ids", List.of(rect), "dx", 10, "dy", 0)),
                        "document");
        check(
                "a right-aligned component dragged right moves right (the Swing canvas moved it"
                        + " left)",
                num(abs(doc, rect).get(0)) == num(before.get(0)) + 10);
        doc =
                Json.obj(
                        edit(
                                from,
                                to,
                                doc,
                                Map.of(
                                        "op",
                                        "mode",
                                        "id",
                                        rect,
                                        "alignKey",
                                        "align_width",
                                        "geomKey",
                                        "width",
                                        "mode",
                                        "AbsThs")),
                        "document");
        doc =
                Json.obj(
                        edit(from, to, doc, Map.of("op", "resize", "id", rect, "w", 128, "h", 40)),
                        "document");
        check(
                "a percent width resizes to the pixels asked for",
                num(abs(doc, rect).get(2)) == 128 && num(abs(doc, rect).get(3)) == 40);
        Map<String, Object> c = comp(doc, rect);
        check(
                "and is stored as sixteen-thousandths of the parent",
                num(c, "w") == Math.round(128 * 16384.0 / 512));

        doc =
                Json.obj(
                        edit(
                                from,
                                to,
                                doc,
                                Map.of(
                                        "op",
                                        "write",
                                        "id",
                                        rect,
                                        "suffix",
                                        ".cs2.Rectangle",
                                        "key",
                                        "color",
                                        "hex",
                                        "FF981F")),
                        "document");
        check(
                "a colour is written as the signed number the file keeps",
                "FF981F".equals(Json.str(comp(doc, rect), "color")));
        Map<String, Object> badHex =
                ask(
                        from,
                        to,
                        "iface.edit",
                        Map.of(
                                "version",
                                num(doc, "version"),
                                "op",
                                "write",
                                "id",
                                rect,
                                "suffix",
                                ".cs2.Rectangle",
                                "key",
                                "color",
                                "hex",
                                "nope"));
        check("a colour that is not six hex digits is refused", Json.str(badHex, "error") != null);
        doc =
                Json.obj(
                        edit(
                                from,
                                to,
                                doc,
                                Map.of(
                                        "op",
                                        "write",
                                        "id",
                                        rect,
                                        "suffix",
                                        ".cs2",
                                        "key",
                                        "actions",
                                        "list",
                                        "Open, Examine")),
                        "document");
        check(
                "op names become a list",
                "Open, Examine".equals(Json.str(comp(doc, rect), "actions")));

        Map<String, Object> stale =
                ask(
                        from,
                        to,
                        "iface.edit",
                        Map.of(
                                "version",
                                num(doc, "version") - 1,
                                "op",
                                "move",
                                "ids",
                                List.of(rect),
                                "dx",
                                1,
                                "dy",
                                0));
        check("an edit against an old document is refused", Json.str(stale, "error") != null);

        r = edit(from, to, doc, Map.of("op", "add", "kind", "text"));
        doc = Json.obj(r, "document");
        int text = (int) num(Json.list(r, "select").get(0));
        doc =
                Json.obj(
                        edit(
                                from,
                                to,
                                doc,
                                Map.of(
                                        "op",
                                        "write",
                                        "id",
                                        text,
                                        "suffix",
                                        ".cs2.Text",
                                        "key",
                                        "text",
                                        "text",
                                        "Hello \"there\"")),
                        "document");
        same(
                "text is written quoted, and read back as written",
                "Hello \"there\"",
                Json.str(comp(doc, text), "text"));
        // What the page shows is what goes back: a second write of it must not
        // escape it again, which is how the Swing sidebar broke files.
        doc =
                Json.obj(
                        edit(
                                from,
                                to,
                                doc,
                                Map.of(
                                        "op",
                                        "write",
                                        "id",
                                        text,
                                        "suffix",
                                        ".cs2.Text",
                                        "key",
                                        "text",
                                        "text",
                                        "Say \"hi\" \\ done")),
                        "document");
        same(
                "quotes and backslashes survive a round trip",
                "Say \"hi\" \\ done",
                Json.str(comp(doc, text), "text"));
        doc =
                Json.obj(
                        edit(
                                from,
                                to,
                                doc,
                                Map.of(
                                        "op",
                                        "write",
                                        "id",
                                        text,
                                        "suffix",
                                        ".cs2.Text",
                                        "key",
                                        "text",
                                        "text",
                                        "Hello \"there\"")),
                        "document");

        // The newest component is already in front: a reorder there must change
        // nothing - including the text edit just made.
        r = edit(from, to, doc, Map.of("op", "reorder", "id", text, "dir", "BOTTOM"));
        doc = Json.obj(r, "document");
        check(
                "a reorder that cannot move says so",
                String.valueOf(r.get("message")).contains("Already at the front"));
        check(
                "and leaves the edit before it alone (the Swing editor undid it)",
                "Hello \"there\"".equals(Json.str(comp(doc, text), "text")));
        r = edit(from, to, doc, Map.of("op", "reorder", "id", text, "dir", "TOP"));
        doc = Json.obj(r, "document");
        check(
                "sending to the back swaps ids and says so",
                num(Json.list(r, "select").get(0)) == 1
                        && "Hello \"there\"".equals(Json.str(comp(doc, 1), "text")));

        doc = result(ask(from, to, "iface.undo", Map.of()));
        check(
                "undo takes the reorder back",
                "Hello \"there\"".equals(Json.str(comp(doc, text), "text")));
        doc = result(ask(from, to, "iface.redo", Map.of()));

        r = edit(from, to, doc, Map.of("op", "delete", "ids", List.of(1)));
        check(
                "delete asks first, changing nothing",
                r.get("confirm") != null
                        && Json.list(Json.obj(r, "document"), "comps").size()
                                == Json.list(doc, "comps").size());
        r =
                edit(
                        from,
                        to,
                        Json.obj(r, "document"),
                        Map.of("op", "delete", "ids", List.of(1), "confirmed", true));
        doc = Json.obj(r, "document");
        check("and deletes when confirmed", Json.list(doc, "comps").size() == 2);
        // A delete leaves the ids that remain alone - ids are how server code finds a component.
        int kept = idOfKind(doc, "Rectangle");
        check("a delete does not renumber what is left", kept == 2);
        r = edit(from, to, doc, Map.of("op", "delete", "ids", List.of(0)));
        check(
                "the artboard cannot be deleted",
                String.valueOf(r.get("message")).contains("cannot be deleted"));

        doc =
                Json.obj(
                        edit(
                                from,
                                to,
                                doc,
                                Map.of("op", "rename", "id", kept, "name", "Close button")),
                        "document");
        check(
                "a rename is kept with the component",
                "Close button".equals(Json.str(comp(doc, kept), "name")));

        result(ask(from, to, "iface.copy", Map.of("ids", List.of(kept))));
        r = edit(from, to, doc, Map.of("op", "paste"));
        doc = Json.obj(r, "document");
        check("paste adds a copy", Json.list(doc, "comps").size() == 3);
        r = edit(from, to, doc, Map.of("op", "duplicate", "ids", List.of(kept)));
        doc = Json.obj(r, "document");
        check("duplicate adds another", Json.list(doc, "comps").size() == 4);

        // What a drop in the Layers tree does: into a layer, then beside a row.
        r = edit(from, to, doc, Map.of("op", "add", "kind", "layer"));
        doc = Json.obj(r, "document");
        int layer;
        layer = (int) num(Json.list(r, "select").get(0));
        int rectNow = idOfKind(doc, "Rectangle");
        List<Object> onScreen = abs(doc, rectNow);
        r = edit(from, to, doc, Map.of("op", "moveInto", "ids", List.of(rectNow), "parent", layer));
        doc = Json.obj(r, "document");
        int moved = (int) num(Json.list(r, "select").get(0));
        same("moving into a layer reparents it", (long) layer, num(comp(doc, moved), "parent"));
        // Position only: a percent size is re-read against the new parent (Reparent, shared with
        // Swing).
        same(
                "and keeps it where it was on screen",
                onScreen.subList(0, 2),
                abs(doc, moved).subList(0, 2));
        r = edit(from, to, doc, Map.of("op", "moveInto", "ids", List.of(moved), "parent", 0));
        doc = Json.obj(r, "document");
        moved = (int) num(Json.list(r, "select").get(0));
        same("and back out again", 0L, num(comp(doc, moved), "parent"));
        doc =
                Json.obj(
                        edit(
                                from,
                                to,
                                doc,
                                Map.of("op", "align", "ids", List.of(moved), "edge", "left")),
                        "document");
        same("align left puts it on its parent's left edge", 0L, num(abs(doc, moved).get(0)));
        doc =
                Json.obj(
                        edit(
                                from,
                                to,
                                doc,
                                Map.of("op", "align", "ids", List.of(moved), "edge", "bottom")),
                        "document");
        same(
                "align bottom puts it on the bottom edge",
                (long) Layout.SCREEN_H,
                num(abs(doc, moved).get(1)) + num(abs(doc, moved).get(3)));

        String stockText = Files.readString(toml.resolve("0_jagex/interface/100.toml"));
        Map<String, Object> saved = result(ask(from, to, "iface.save", Map.of()));
        Path patch = toml.resolve("1_patches/interface/100.toml");
        check(
                "save writes the patch",
                Files.isRegularFile(patch)
                        && String.valueOf(saved.get("message")).startsWith("Saved"));
        check(
                "the stock layer is never written",
                stockText.equals(Files.readString(toml.resolve("0_jagex/interface/100.toml"))));
        check("what is saved is what was edited", Files.readString(patch).contains("Close button"));

        // Somebody else writes the file; the next save has to ask.
        Files.writeString(patch, Files.readString(patch) + "\n# changed elsewhere\n");
        doc = Json.obj(saved, "document");
        doc =
                Json.obj(
                        edit(
                                from,
                                to,
                                doc,
                                Map.of("op", "move", "ids", List.of(kept), "dx", 3, "dy", 3)),
                        "document");
        Map<String, Object> ask1 = result(ask(from, to, "iface.save", Map.of()));
        check(
                "a file changed on disk is not overwritten unasked",
                "changed".equals(ask1.get("confirm"))
                        && Files.readString(patch).contains("# changed elsewhere"));
        Map<String, Object> forced = result(ask(from, to, "iface.save", Map.of("changedOk", true)));
        check(
                "and is when asked",
                String.valueOf(forced.get("message")).startsWith("Saved")
                        && !Files.readString(patch).contains("# changed elsewhere"));

        Map<String, Object> next = result(ask(from, to, "iface.nextId", Map.of()));
        check("a new widget's id defaults past the highest", num(next, "id") == 101);
        Map<String, Object> as = result(ask(from, to, "iface.saveAs", Map.of("id", 101)));
        check(
                "save as writes a new widget and follows it",
                Files.isRegularFile(toml.resolve("1_patches/interface/101.toml"))
                        && "101.toml".equals(Json.str(Json.obj(as, "document"), "name")));
        Map<String, Object> again = result(ask(from, to, "iface.saveAs", Map.of("id", 100)));
        check("save as onto an existing file asks", again.get("exists") != null);

        Map<String, Object> made =
                result(ask(from, to, "iface.create", Map.of("template", "WINDOW", "id", 102)));
        check(
                "a new window without 855 to copy falls back to a blank root, and says so",
                Files.isRegularFile(toml.resolve("1_patches/interface/102.toml"))
                        && String.valueOf(made.get("message")).contains("blank root"));
        Map<String, Object> copied =
                result(
                        ask(
                                from,
                                to,
                                "iface.create",
                                Map.of("template", "DUPLICATE", "id", 103, "source", "100.toml")));
        check(
                "a new widget can copy another",
                Files.readString(toml.resolve("1_patches/interface/103.toml"))
                                .contains("Close button")
                        && "103.toml".equals(Json.str(Json.obj(copied, "document"), "name")));

        scripts(from, to, Json.obj(copied, "document"));

        st = result(ask(from, to, "iface.state", Map.of()));
        check(
                "custom now lists what was made",
                Json.list(st, "custom")
                        .containsAll(List.of("100.toml", "101.toml", "102.toml", "103.toml")));
        List<Object> fonts = (List<Object>) ask(from, to, "iface.fonts", Map.of()).get("result");
        check(
                "fonts a cache does not have are reported, not thrown",
                fonts.size() == 4
                        && fonts.stream()
                                .allMatch(f ->
                                        Boolean.FALSE.equals(
                                                ((Map<String, Object>) f).get("available"))));
    }

    /**
     * Script hooks: what the game's own scripts draw shows on the artboard, a hook the server could
     * not read is refused, and an emptied one is taken out.
     */
    @SuppressWarnings("unchecked")
    private static void scripts(BufferedReader from, BufferedWriter to, Map<String, Object> doc)
            throws Exception {
        int root = 0;
        List<Object> box = abs(doc, root);
        int w = (int) num(box.get(2)), h = (int) num(box.get(3));
        check(
                "every hook the format has is offered",
                Json.list(doc, "scriptEvents").size() == Listeners.NAMES.size());

        doc = Json.obj(edit(from, to, doc, hook(root, "on_load", "93(id)")), "document");
        Map<String, Object> c = comp(doc, root);
        Map<String, Object> first = (Map<String, Object>) Json.list(c, "scripts").get(0);
        same("a hook is listed as written", "93(id)", first.get("text"));
        same("with what its script is", "stone button", first.get("label"));
        List<Object> load = Json.list(Json.obj(c, "drawn"), "load");
        same("a stone button is a middle, four corners and four edges", 9, load.size());
        Map<String, Object> middle = (Map<String, Object>) load.get(0);
        same(
                "its middle is sprite 297, one pixel in all round",
                List.of(297L, 1L, 1L, (long) w - 2, (long) h - 2),
                List.of(
                        num(middle, "sprite"),
                        num(middle, "x"),
                        num(middle, "y"),
                        num(middle, "w"),
                        num(middle, "h")));
        Map<String, Object> topRight = (Map<String, Object>) load.get(2);
        same(
                "and its top right corner sits in the corner",
                List.of(914L, (long) w - 9, 0L),
                List.of(num(topRight, "sprite"), num(topRight, "x"), num(topRight, "y")));

        doc = Json.obj(edit(from, to, doc, hook(root, "on_mouse_over", "772(id)")), "document");
        Map<String, Object> over =
                (Map<String, Object>) Json.list(Json.obj(comp(doc, root), "drawn"), "over").get(0);
        same("the mouse-over script draws the darker stone", 897L, num(over, "sprite"));

        Map<String, Object> bad =
                ask(
                        from,
                        to,
                        "iface.edit",
                        Map.of(
                                "version",
                                num(doc, "version"),
                                "op",
                                "script",
                                "id",
                                root,
                                "event",
                                "on_timer",
                                "text",
                                "93(id"));
        check(
                "a hook the server could not read is refused",
                String.valueOf(bad.get("error")).contains("could not read"));

        doc =
                Json.obj(
                        edit(from, to, doc, hook(root, "on_load", "227(id, \"Well of Goodwill\")")),
                        "document");
        load = Json.list(Json.obj(comp(doc, root), "drawn"), "load");
        Map<String, Object> title = (Map<String, Object>) load.get(1);
        same(
                "the window frame's title is the hook's text, in orange",
                List.of("Well of Goodwill", "FF981F"),
                Arrays.asList(title.get("text"), title.get("color")));
        Map<String, Object> close = (Map<String, Object>) load.get(load.size() - 1);
        same(
                "and its close button sits 3 in from the right, lit under the mouse",
                List.of(535L, 536L, (long) w - 26 - 3, 6L),
                List.of(
                        num(close, "sprite"),
                        num(close, "hoverSprite"),
                        num(close, "x"),
                        num(close, "y")));

        doc = Json.obj(edit(from, to, doc, hook(root, "on_timer", "714(id)")), "document");
        Map<String, Object> timer =
                (Map<String, Object>)
                        Json.list(comp(doc, root), "scripts").stream()
                                .filter(s ->
                                        "on_timer".equals(((Map<String, Object>) s).get("event")))
                                .findFirst()
                                .orElse(Map.of());
        check(
                "a script UCM does not know is listed, unnamed and undrawn",
                num(timer, "script") == 714
                        && timer.get("label") == null
                        && Json.obj(comp(doc, root), "drawn").size() == 2);

        doc = Json.obj(edit(from, to, doc, hook(root, "on_mouse_over", "")), "document");
        check(
                "emptying a hook takes it out",
                Json.obj(comp(doc, root), "drawn").get("over") == null
                        && Json.list(comp(doc, root), "scripts").size() == 2);
        doc = result(ask(from, to, "iface.undo", Map.of()));
        check("and undo puts it back", Json.obj(comp(doc, root), "drawn").get("over") != null);

        String dump =
                "[4]\nx = 0\n\n[4.cs2]\non_load = '227(id, \"Tournament Supplies\")'\n"
                        + "on_mouse_over = \"44(id, 1107:3, \\\"x\\\")\"\n";
        Map<String, String> read = Listeners.of(dump, 4);
        same(
                "a TOML cache's literal strings and a server's escaped ones both read",
                List.of("227(id, \"Tournament Supplies\")", "44(id, 1107:3, \"x\")"),
                List.of(read.get("on_load"), read.get("on_mouse_over")));
        Listeners.Hook frame = Listeners.parse(read.get("on_load"));
        List<ScriptDrawings.Piece> small = ScriptDrawings.draw(frame, 100, 80);
        same(
                "the frame's side edges are 60 short of the box and start 15 outside it",
                List.of(-15, 30, 36, 20),
                List.of(small.get(6).x(), small.get(6).y(), small.get(6).w(), small.get(6).h()));
    }

    private static Map<String, Object> hook(int id, String event, String text) {
        return Map.of("op", "script", "id", id, "event", event, "text", text);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> comp(Map<String, Object> doc, int id) {
        for (Object o : Json.list(doc, "comps")) {
            Map<String, Object> c = (Map<String, Object>) o;
            if (num(c, "id") == id) return c;
        }
        return Map.of();
    }

    @SuppressWarnings("unchecked")
    private static int idOfKind(Map<String, Object> doc, String kind) {
        for (Object o : Json.list(doc, "comps")) {
            Map<String, Object> c = (Map<String, Object>) o;
            if (kind.equals(c.get("kind"))) return (int) num(c, "id");
        }
        return -1;
    }

    private static List<Object> abs(Map<String, Object> doc, int id) {
        return Json.list(comp(doc, id), "abs");
    }

    private static Map<String, Object> edit(
            BufferedReader from,
            BufferedWriter to,
            Map<String, Object> doc,
            Map<String, Object> change)
            throws Exception {
        Map<String, Object> p = new java.util.LinkedHashMap<>(change);
        p.put("version", num(doc, "version"));
        return result(ask(from, to, "iface.edit", p));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> result(Map<String, Object> reply) {
        if (Json.str(reply, "error") != null) throw new AssertionError(Json.str(reply, "error"));
        return (Map<String, Object>) reply.get("result");
    }

    private static long num(Map<String, Object> m, String key) {
        return num(m.get(key));
    }

    private static long num(Object o) {
        return o instanceof Number n ? n.longValue() : Long.MIN_VALUE;
    }

    /** A reply by id; events the engine sends in between are skipped. */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> ask(
            BufferedReader from, BufferedWriter to, String method, Map<String, Object> params)
            throws Exception {
        int id = nextId++;
        to.write(Json.write(Map.of("id", id, "method", method, "params", params)) + "\n");
        to.flush();
        while (true) {
            String line = from.readLine();
            if (line == null) throw new AssertionError("the engine went away during " + method);
            Map<String, Object> got = (Map<String, Object>) Json.parse(line);
            if (got.get("event") != null) continue;
            return got;
        }
    }
}
