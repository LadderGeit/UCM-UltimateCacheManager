package com.ucm;

/**
 * The app's name and version.
 *
 * <p>The version is written here and nowhere else. It used to be written in two places, each with a
 * comment asking whoever changed one to remember the other; they drifted regardless - the status
 * bar read 0.2.7 while the installer said 0.2.8. The packager, the release tools and the website
 * read this line now, so the running app and the installer cannot disagree.
 *
 * <p>Keep the shape {@code = "1.2.3";} on one line: that is what they match on, and they fail
 * loudly rather than ship a build with no version if it stops looking like that.
 */
public final class Version {

    public static final String APP_NAME = "Ultimate Cache Manager";
    public static final String VERSION = "0.8.6";

    private Version() {}
}
