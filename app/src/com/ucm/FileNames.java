package com.ucm;

/** The file extensions UCM reads and writes, and taking one off a name. */
public final class FileNames {

    public static final String JSON = ".json", TOML = ".toml", PNG = ".png";

    private FileNames() {}

    /** [name] without [suffix], which the caller has already checked it ends with. */
    public static String without(String name, String suffix) {
        return name.substring(0, name.length() - suffix.length());
    }
}
