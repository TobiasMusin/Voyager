package io.github.tomusin.voyager.utils;

import java.util.concurrent.CompletionException;
import java.util.concurrent.ForkJoinPool;
import java.util.function.IntConsumer;
import java.util.stream.IntStream;

/**
 * Runs an index-addressed loop over a bounded number of worker threads.
 *
 * <p>The common pool is deliberately not used: its size is fixed at VM startup and it is shared
 * with everything else in the process, so a reader asking for N workers would get N-1 at best and
 * could be starved by unrelated work. A dedicated pool per phase costs microseconds and gives the
 * caller the concurrency it asked for.
 *
 * <p>Callers must write their results into slots addressed by the loop index, so the order in which
 * the work runs can never change the result.
 */
public final class Parallel {

    private Parallel() {
    }

    /** Resolves {@code 0} to "one per available processor". */
    public static int effectiveWorkers(int workers) {
        return workers > 0 ? workers : Runtime.getRuntime().availableProcessors();
    }

    /** True when {@code items} elements are worth spreading over more than one thread. */
    public static boolean worthRunning(int workers, int items) {
        return items > 1 && effectiveWorkers(workers) > 1;
    }

    /**
     * Applies {@code body} to every index in {@code [0, items)}, in parallel where that is worth
     * it. A failure from the body is rethrown exactly as it was thrown, so callers cannot tell a
     * parallel run from a sequential one.
     */
    public static void forEach(int workers, int items, IntConsumer body) {
        int n = effectiveWorkers(workers);
        if (items <= 1 || n <= 1) {
            for (int i = 0; i < items; i++) {
                body.accept(i);
            }
            return;
        }
        Runnable work = () -> IntStream.range(0, items).parallel().forEach(body);
        try (ForkJoinPool pool = new ForkJoinPool(n)) {
            pool.submit(work).join();
        } catch (CompletionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw e;
        }
    }
}
