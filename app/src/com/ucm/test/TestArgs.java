package com.ucm.test;

import java.io.File;

/** The optional folder a suite's real-data checks run over, as {@code test.bat} passes it. */
final class TestArgs {
    private TestArgs() {}

    /**
     * The folder named by the first argument, or null when none was given. {@code test.bat} always
     * passes its path argument, so a run without a cache path arrives as an empty string and must
     * count as "not given": otherwise a suite looks for widgets in the current folder, finds none
     * and fails a check meant for a real folder.
     */
    static File folder(String[] args) {
        if (args.length == 0 || args[0].isBlank()) {
            System.out.println("  (no cache path given - skipped the real-data checks)");
            return null;
        }
        return new File(args[0]);
    }
}
