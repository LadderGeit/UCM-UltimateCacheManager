package com.ucm.update;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.prefs.Preferences;

/**
 * Counts that UCM was used today, and nothing else.
 *
 * <p>Once a day at most, as the engine starts, one request goes to {@link #DEFAULT_URL} with a body
 * of two yes-or-no answers: {@code {"first":true,"month":false}}. {@code first} is whether this
 * install has never been counted before, {@code month} whether this is its first count this
 * calendar month. That is the whole of it: no id, no version, no paths, no settings, and the server
 * keeps no address. Three daily totals come out of it - how many installs ran that day, how many
 * were new, how many were new that month - which is what "how many people use this" needs, and
 * nothing in them can be traced back to anybody.
 *
 * <p>What this install remembers, it remembers here and only here: the last day it was counted, and
 * that it has been counted at all. Both are written only once the server has said yes, so a count
 * that did not arrive is tried again at the next start rather than lost, and never sent twice for
 * one day.
 *
 * <p>Like {@link UpdateCheck}, every failure is silent and nothing waits on it. Only an installed
 * copy is counted: the shell passes {@code -Ducm.usage=on} when it runs packaged, so a checkout,
 * the tests and scripted runs, which start the engine without it, never are.
 */
public final class UsageCount {

    /** Where the count goes. */
    public static final String DEFAULT_URL = "https://laddergoat.dev/api/ucm/usage";

    /**
     * Turns the count on for this run: {@code -Ducm.usage=on}, which only the installed app passes.
     */
    static final String SWITCH = "ucm.usage";

    /** Sends the count somewhere else, for the tests: {@code -Ducm.usage.url=...}. */
    static final String URL_PROPERTY = "ucm.usage.url";

    /** The last day this install was counted, as {@code 2026-12-11}. */
    static final String LAST_DAY = "lastDay";

    /** Whether this install has ever been counted. */
    static final String COUNTED = "counted";

    /**
     * As {@link UpdateCheck}: nothing is waiting, so a slow connection is abandoned after a few
     * seconds.
     */
    private static final int TIMEOUT_MS = 6000;

    /** At most this much of the (empty) answer is read before closing. */
    private static final int DRAIN_BYTES = 1024;

    /** The user agent: the app's name and nothing more, so not even the version travels. */
    private static final String USER_AGENT = "UltimateCacheManager";

    /** What one count says. */
    public record Visit(boolean first, boolean month) {
        /** Exactly the body sent. */
        public String json() {
            return "{\"first\":" + first + ",\"month\":" + month + "}";
        }
    }

    private UsageCount() {}

    /**
     * Counts today in the background, when this run is counted at all and today has not been
     * counted yet.
     */
    public static void startInBackground(Preferences store) {
        if (!enabled()) {
            return;
        }
        Thread t =
                new Thread(
                        () ->
                                count(
                                        store,
                                        LocalDate.now(),
                                        System.getProperty(URL_PROPERTY, DEFAULT_URL)),
                        "usage-count");
        t.setDaemon(true);
        t.start();
    }

    public static boolean enabled() {
        return "on".equalsIgnoreCase(System.getProperty(SWITCH, ""));
    }

    /**
     * What to send for {@code today}, or null when today has been counted. {@code lastDay} is what
     * the store holds (null or unreadable for never), {@code counted} whether it has ever been
     * counted.
     */
    public static Visit due(LocalDate today, String lastDay, boolean counted) {
        LocalDate last = parse(lastDay);
        if (last != null && last.equals(today)) {
            return null;
        }
        boolean newMonth = last == null || !YearMonth.from(last).equals(YearMonth.from(today));
        return new Visit(!counted, newMonth);
    }

    /**
     * Sends today's count if it is due, and remembers it once it has arrived. True when one was
     * sent.
     */
    public static boolean count(Preferences store, LocalDate today, String url) {
        try {
            Visit visit = due(today, store.get(LAST_DAY, null), store.getBoolean(COUNTED, false));
            if (visit == null || !send(url, visit.json())) {
                return false;
            }
            store.put(LAST_DAY, today.toString());
            store.putBoolean(COUNTED, true);
            store.flush();
            return true;
        } catch (Exception e) {
            // Silent on purpose - see the class comment.
            return false;
        }
    }

    /** Deliberately {@code HttpURLConnection}, for the reason {@link UpdateCheck#fetch} gives. */
    private static boolean send(String url, String body) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) URI.create(url).toURL().openConnection();
        try {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            connection.setConnectTimeout(TIMEOUT_MS);
            connection.setReadTimeout(TIMEOUT_MS);
            connection.setRequestMethod("POST");
            connection.setUseCaches(false);
            connection.setInstanceFollowRedirects(false);
            connection.setDoOutput(true);
            connection.setFixedLengthStreamingMode(bytes.length);
            connection.setRequestProperty("User-Agent", USER_AGENT);
            connection.setRequestProperty("Content-Type", "application/json");
            try (OutputStream out = connection.getOutputStream()) {
                out.write(bytes);
            }
            int code = connection.getResponseCode();
            // The answer has nothing in it; reading it out lets the connection close cleanly.
            try (InputStream in =
                    code < HttpURLConnection.HTTP_BAD_REQUEST
                            ? connection.getInputStream()
                            : connection.getErrorStream()) {
                if (in != null) in.readNBytes(DRAIN_BYTES);
            }
            return code >= HttpURLConnection.HTTP_OK && code < HttpURLConnection.HTTP_MULT_CHOICE;
        } finally {
            connection.disconnect();
        }
    }

    private static LocalDate parse(String day) {
        if (day == null || day.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(day);
        } catch (DateTimeParseException e) {
            return null;
        }
    }
}
