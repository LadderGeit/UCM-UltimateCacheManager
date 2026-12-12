package com.ucm.test;

import com.ucm.engine.Json;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.prefs.Preferences;

/**
 * The desktop shell's engine, spoken to the way the shell speaks to it.
 *
 * <p>The JSON reader and writer first, then the real engine as a child process over a pipe: the
 * ready message, requests answered by id, an unknown request refused rather than crashing, and
 * standard output carrying nothing but protocol - one stray println there would be read by the
 * shell as a broken message.
 *
 * <p>Only requests that read. Settings are the user's real preferences, so nothing here saves,
 * signs in or out, or deletes.
 */
public final class EngineTests {

    private static int passed;
    private static final List<String> failures = new ArrayList<>();

    private static void check(String what, boolean ok) {
        if (ok) {
            passed++;
            System.out.println("  ok    " + what);
        } else {
            failures.add(what);
            System.out.println("  FAIL  " + what);
        }
    }

    /**
     * The preferences node the test's engine keeps its settings in. Never the real app's: the
     * engine writes settings and clears what older versions kept at start, which on the real node
     * would change the installed app's.
     */
    private static final String PREFS_NODE = "ucm-engine-test-" + ProcessHandle.current().pid();

    public static void main(String[] args) throws Exception {
        json();
        try {
            engine();
        } finally {
            Preferences.userRoot().node(PREFS_NODE).removeNode();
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

    @SuppressWarnings("unchecked")
    private static void json() {
        Object v =
                Json.parse(
                        "{\"a\":[1,2.5,-3e2,true,false,null],\"b\":{\"c\":\"x\\ny\\u0041\\\"\"}}");
        Map<String, Object> m = (Map<String, Object>) v;
        List<Object> a = (List<Object>) m.get("a");
        check("integers read as Long", Long.valueOf(1).equals(a.get(0)));
        check("fractions read as Double", Double.valueOf(2.5).equals(a.get(1)));
        check("exponents read as Double", Double.valueOf(-300).equals(a.get(2)));
        check(
                "true, false and null",
                Boolean.TRUE.equals(a.get(3))
                        && Boolean.FALSE.equals(a.get(4))
                        && a.get(5) == null
                        && a.size() == 6);
        check("escapes decoded", "x\nyA\"".equals(Json.str(Json.obj(m, "b"), "c")));

        String tricky = "C:\\Users\\a \"b\"\ttab\u2028line";
        Object back = Json.parse(Json.write(Map.of("p", tricky)));
        check(
                "a Windows path with quotes and tabs survives a round trip",
                tricky.equals(Json.str((Map<String, Object>) back, "p")));
        check(
                "written on one line",
                !Json.write(Map.of("p", "a\nb\u2028c")).contains("\n")
                        && !Json.write(Map.of("p", "\u2028")).contains("\u2028"));
        check("a File is written as its path", Json.write(new File("C:\\x")).equals("\"C:\\\\x\""));

        for (String bad : new String[] {"{", "[1,]", "{\"a\" 1}", "\"unterminated", "tru", "1 2"}) {
            boolean threw = false;
            try {
                Json.parse(bad);
            } catch (IllegalArgumentException ex) {
                threw = true;
            }
            check("refuses " + bad, threw);
        }
    }

    @SuppressWarnings("unchecked")
    private static void engine() throws Exception {
        String classpath = System.getProperty("java.class.path");
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        ProcessBuilder pb =
                new ProcessBuilder(
                        java,
                        "-Djava.awt.headless=true",
                        "-Ducm.prefs.node=" + PREFS_NODE,
                        "-cp",
                        classpath,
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
            Map<String, Object> ready = (Map<String, Object>) Json.parse(from.readLine());
            check("the engine announces itself first", "ready".equals(Json.str(ready, "event")));

            Map<String, Object> hello = ask(from, to, 1, "app.hello", "{}");
            Map<String, Object> said = Json.obj(hello, "result");
            check(
                    "app.hello answers with the version",
                    said != null && com.ucm.Version.VERSION.equals(Json.str(said, "version")));

            Map<String, Object> list = ask(from, to, 2, "editors.list", "{}");
            List<Object> editors = Json.list(list, "result");
            // The home screen's nine, each once: the seven editors, the Browser and the Shop Editor
            // still to come.
            java.util.Set<String> ids = new java.util.HashSet<>();
            boolean described = true;
            for (Object e : editors) {
                Map<String, Object> m = (Map<String, Object>) e;
                ids.add(Json.str(m, "id"));
                described &= Json.str(m, "title") != null && Json.str(m, "section") != null;
            }
            check(
                    "editors.list names every editor once (" + editors.size() + ")",
                    editors.size() == 9
                            && ids.size() == 9
                            && ids.containsAll(List.of("map-editor", "npc-editor", "shop-editor"))
                            && described);

            Path empty = Files.createTempDirectory("ucm-engine");
            try {
                String params =
                        Json.write(Map.of("cache", empty.toString(), "overrides", Map.of()));
                Map<String, Object> d =
                        Json.obj(ask(from, to, 3, "settings.describe", params), "result");
                check(
                        "a folder with no cache in it is called out",
                        "bad".equals(Json.str(Json.obj(d, "cache"), "state")));
                check("five folders are reported under it", Json.list(d, "found").size() == 5);
            } finally {
                Files.deleteIfExists(empty);
            }

            Map<String, Object> unknown = ask(from, to, 4, "no.such.thing", "{}");
            check(
                    "an unknown request is refused, by id",
                    Long.valueOf(4).equals(unknown.get("id"))
                            && Json.str(unknown, "error") != null);

            to.write("this is not json\n");
            to.flush();
            Map<String, Object> garbage = (Map<String, Object>) Json.parse(from.readLine());
            check(
                    "a malformed line is answered with an error, not a crash",
                    Json.str(garbage, "error") != null && garbage.get("id") == null);

            Map<String, Object> still = ask(from, to, 5, "app.hello", "{}");
            check("and the engine keeps going afterwards", Json.obj(still, "result") != null);
        } finally {
            to.close();
        }
        check(
                "closing its input ends the engine",
                engine.waitFor(10, TimeUnit.SECONDS) && engine.exitValue() == 0);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> ask(
            BufferedReader from, BufferedWriter to, int id, String method, String params)
            throws Exception {
        to.write("{\"id\":" + id + ",\"method\":\"" + method + "\",\"params\":" + params + "}\n");
        to.flush();
        String line = from.readLine();
        Object got = Json.parse(line);
        return (Map<String, Object>) got;
    }
}
