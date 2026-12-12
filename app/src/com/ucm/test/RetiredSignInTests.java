package com.ucm.test;

import com.ucm.Settings;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.prefs.Preferences;

/**
 * Versions before 0.7.0 kept a sign-in: an email address and two switches in the settings, and the
 * session in ~/.ucm/licence.json. 0.7.0 has no accounts and removes all of it at start
 * (Settings.forgetRetiredSignIn), so an update leaves nobody's address behind. Runs on a
 * preferences node and a file of its own, never the real ones.
 */
public final class RetiredSignInTests {

    private static final String UPDATE_URL = "https://example.invalid/latest.json";

    private static int passed;
    private static int failed;

    private RetiredSignInTests() {}

    public static void main(String[] args) throws Exception {
        Preferences node =
                Preferences.userRoot()
                        .node("ucm-retired-sign-in-test-" + ProcessHandle.current().pid());
        Path folder = Files.createTempDirectory("ucm-retired-sign-in");
        Path licence = folder.resolve("licence.json");
        try {
            forgetsWhatWasKept(node, licence);
            leavesEverythingElse(node, licence);
            findsNothingTheSecondTime(node, licence);
        } finally {
            node.removeNode();
            Files.deleteIfExists(licence);
            Files.deleteIfExists(folder);
        }
        System.out.println();
        System.out.println(passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }

    private static void forgetsWhatWasKept(Preferences node, Path licence) throws Exception {
        node.putBoolean("rememberSignIn", true);
        node.putBoolean("autoSignIn", true);
        node.put("signInEmail", "someone@example.invalid");
        Files.writeString(licence, "{}");
        Settings.forgetRetiredSignIn(node, licence);
        check("the email address is gone", node.get("signInEmail", null) == null);
        check("remember me is gone", node.get("rememberSignIn", null) == null);
        check("sign in automatically is gone", node.get("autoSignIn", null) == null);
        check("the saved session is gone", !Files.exists(licence));
    }

    private static void leavesEverythingElse(Preferences node, Path licence) {
        node.put("updateUrl", UPDATE_URL);
        Settings.forgetRetiredSignIn(node, licence);
        check("other settings stay", UPDATE_URL.equals(node.get("updateUrl", null)));
    }

    private static void findsNothingTheSecondTime(Preferences node, Path licence) {
        Settings.forgetRetiredSignIn(node, licence);
        check("a start with nothing left to remove does nothing", !Files.exists(licence));
    }

    private static void check(String what, boolean ok) {
        System.out.println((ok ? "  ok    " : "  FAIL  ") + what);
        if (ok) passed++;
        else failed++;
    }
}
