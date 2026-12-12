package com.ucm.render;

import java.util.Collection;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * The renderer's worker pool.
 *
 * <p>One pool for the whole application, created once. A frame that spun up its own threads would
 * pay for starting eight of them sixty times a second, which costs more than the drawing they were
 * started for.
 *
 * <p>Daemon threads on purpose: these exist to help draw a frame and have no work of their own to
 * finish, so they must never be the reason the process stays alive after the last window closes.
 */
public final class Threads {

    /**
     * Sized to the machine, minus nothing.
     *
     * <p>The calling thread waits for the workers rather than joining in, so one core is idle
     * during a parallel pass either way; giving the pool a full set means the split is even when
     * the caller is the event thread and has nothing else to do.
     */
    private static final int SIZE = Math.max(1, Runtime.getRuntime().availableProcessors());

    private static final ExecutorService POOL =
            Executors.newFixedThreadPool(
                    SIZE,
                    r -> {
                        Thread t = new Thread(r, "ucm-render");
                        t.setDaemon(true);
                        return t;
                    });

    /**
     * Whether passes that can split themselves should.
     *
     * <p>Off with {@code -Ducm.render.threads=off}. Two reasons it exists: a threaded rasteriser is
     * the sort of thing that turns out to differ from the single-threaded one on somebody else's
     * machine, and this is the switch that tells you in one run whether that is what you are
     * looking at - and the tests use it to prove the two paths agree pixel for pixel.
     */
    private static boolean parallel =
            !"off".equalsIgnoreCase(System.getProperty("ucm.render.threads", "on"));

    public static boolean parallel() {
        return parallel;
    }

    /** For the tests, which render the same frame both ways and compare. */
    public static void setParallel(boolean on) {
        parallel = on;
    }

    private Threads() {}

    /** How many workers there are, for a caller deciding how to split its work. */
    public static int workers() {
        return SIZE;
    }

    /**
     * Runs every task and waits for all of them.
     *
     * <p>A task that throws takes the whole frame down with it rather than leaving a band
     * unpainted: a renderer that silently drops a strip of the screen is far harder to diagnose
     * than one that says what went wrong.
     */
    public static void runAll(Collection<? extends Callable<Void>> work) {
        if (work.isEmpty()) {
            return;
        }
        if (work.size() == 1) {
            // Nothing to gain from a hand-off, and it keeps the stack readable
            // when something in the one task fails.
            try {
                work.iterator().next().call();
            } catch (Exception e) {
                throw new IllegalStateException("render task failed", e);
            }
            return;
        }
        try {
            List<Future<Void>> running = POOL.invokeAll(work);
            for (Future<Void> f : running) {
                f.get();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException e) {
            throw new IllegalStateException("render task failed", e.getCause());
        }
    }
}
