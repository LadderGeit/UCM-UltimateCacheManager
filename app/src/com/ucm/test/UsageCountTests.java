package com.ucm.test;

import com.sun.net.httpserver.HttpServer;
import com.ucm.update.UsageCount;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.prefs.Preferences;

/**
 * The usage count: what it sends, when, and that it sends nothing else.
 *
 * <p>java -cp out com.ucm.test.UsageCountTests
 *
 * <p>Against a stand-in server on the loopback address, with a preferences node of its own that is
 * removed afterwards. The point of the count is that it says two yes-or-no things and no more, so
 * the body is compared whole, and the headers are checked for anything that could tell one install
 * from another.
 */
public final class UsageCountTests {

    private static int passed;
    private static int failed;

    private UsageCountTests() {}

    public static void main(String[] args) throws Exception {
        decidesWhatIsDue();
        sendsTwoAnswersOnce();
        System.out.println(passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    private static void decidesWhatIsDue() {
        LocalDate day = LocalDate.of(2026, 12, 11);
        check(
                "a first run is first and new this month",
                "{\"first\":true,\"month\":true}".equals(body(UsageCount.due(day, null, false))));
        check(
                "the same day again sends nothing",
                body(UsageCount.due(day, "2026-12-11", true)) == null);
        check(
                "the next day is neither first nor new this month",
                "{\"first\":false,\"month\":false}"
                        .equals(body(UsageCount.due(day.plusDays(1), "2026-12-11", true))));
        check(
                "a new month is new this month",
                "{\"first\":false,\"month\":true}"
                        .equals(
                                body(
                                        UsageCount.due(
                                                LocalDate.of(2027, 1, 2), "2026-12-31", true))));
        check(
                "the same month a year on is new this month",
                "{\"first\":false,\"month\":true}"
                        .equals(
                                body(
                                        UsageCount.due(
                                                LocalDate.of(2027, 12, 1), "2026-12-01", true))));
        check(
                "an unreadable last day counts as never",
                "{\"first\":false,\"month\":true}"
                        .equals(body(UsageCount.due(day, "not a date", true))));
        String was = System.getProperty("ucm.usage");
        System.clearProperty("ucm.usage");
        check(
                "off unless asked for, so tests and checkouts are never counted",
                !UsageCount.enabled());
        System.setProperty("ucm.usage", "on");
        check("-Ducm.usage=on, as the installed app passes, switches it on", UsageCount.enabled());
        if (was == null) System.clearProperty("ucm.usage");
        else System.setProperty("ucm.usage", was);
    }

    private static void sendsTwoAnswersOnce() throws Exception {
        List<String> bodies = new ArrayList<>();
        List<String> problems = new ArrayList<>();
        AtomicInteger answer = new AtomicInteger(204);
        HttpServer server =
                HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext(
                "/api/ucm/usage",
                ex -> {
                    if (!"POST".equals(ex.getRequestMethod()))
                        problems.add("method " + ex.getRequestMethod());
                    for (String name : List.of("Cookie", "Authorization", "X-Forwarded-For")) {
                        if (ex.getRequestHeaders().containsKey(name))
                            problems.add("header " + name);
                    }
                    String agent = ex.getRequestHeaders().getFirst("User-Agent");
                    if (!"UltimateCacheManager".equals(agent)) problems.add("user agent " + agent);
                    if (ex.getRequestURI().getRawQuery() != null)
                        problems.add("query " + ex.getRequestURI().getRawQuery());
                    bodies.add(
                            new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                    ex.sendResponseHeaders(answer.get(), -1);
                    ex.close();
                });
        server.start();
        Preferences store =
                Preferences.userRoot().node("ucm-usage-test-" + ProcessHandle.current().pid());
        try {
            String url =
                    "http://"
                            + InetAddress.getLoopbackAddress().getHostAddress()
                            + ":"
                            + server.getAddress().getPort()
                            + "/api/ucm/usage";
            LocalDate day = LocalDate.of(2026, 12, 11);

            check("the first run is sent", UsageCount.count(store, day, url));
            check(
                    "its body is the two answers and nothing else",
                    bodies.size() == 1 && "{\"first\":true,\"month\":true}".equals(bodies.get(0)));
            check(
                    "the same day is not sent twice",
                    !UsageCount.count(store, day, url) && bodies.size() == 1);

            answer.set(500);
            check(
                    "a refused count is not remembered",
                    !UsageCount.count(store, day.plusDays(1), url)
                            && "2026-12-11".equals(store.get("lastDay", null)));
            answer.set(204);
            check(
                    "and is sent again at the next start",
                    UsageCount.count(store, day.plusDays(1), url)
                            && "{\"first\":false,\"month\":false}"
                                    .equals(bodies.get(bodies.size() - 1)));

            check(
                    "an unreachable server is silent and not remembered",
                    !UsageCount.count(store, day.plusDays(2), "http://127.0.0.1:1/api/ucm/usage")
                            && "2026-12-12".equals(store.get("lastDay", null)));

            check(
                    "the store holds the day and that it was counted, nothing more",
                    List.of(store.keys()).equals(List.of("lastDay", "counted"))
                            || List.of(store.keys()).equals(List.of("counted", "lastDay")));
            check("nothing identifying was sent (" + problems + ")", problems.isEmpty());
        } finally {
            server.stop(0);
            store.removeNode();
        }
    }

    private static String body(UsageCount.Visit v) {
        return v == null ? null : v.json();
    }

    private static void check(String what, boolean ok) {
        if (ok) {
            passed++;
        } else {
            failed++;
            System.out.println("FAIL " + what);
        }
    }
}
