package io.github.tomusin.voyager.utils;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ForkJoinTask;
import java.util.concurrent.ForkJoinWorkerThread;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntConsumer;
import java.util.stream.IntStream;

/**
 * Parallel decode helpers.
 *
 * <p>Decoding a JT file is CPU-bound: segment headers, then their payloads. Virtual threads do not
 * help here, so the work runs on platform threads. A caller that decodes more than one file owns a
 * single {@link ForkJoinPool} and hands it to
 * {@link #forEach(ForkJoinPool, int, IntConsumer)}; the per-file barriers then share one queue of
 * work instead of each file minting its own pool. Minting a pool per file and phase costs more than
 * the work it schedules: over 68 files it peaked at 1872 OS threads and spent ~10 s more cpu time
 * than one shared pool, which peaks at ~122 threads. It also strands work, because work-stealing
 * cannot cross a pool boundary: a file parked at a barrier idles its workers while another file's
 * segments wait in a different pool.
 *
 * <p>Without a supplied pool, {@link #forEach(int, int, IntConsumer)} mints its own rather than
 * using the common pool, so a decode burst cannot starve unrelated parallel streams.
 */
public final class Parallel {

	private Parallel() {
	}

	/**
	 * Creates a pool sized by {@link #effectiveWorkers(int)}. The caller owns it and must close it.
	 */
	public static ForkJoinPool newPool() {
		return new ForkJoinPool(effectiveWorkers(0));
	}

	/** Creates a pool with {@code workers} threads, or {@link #effectiveWorkers(int)} if it is 0. */
	public static ForkJoinPool newPool(int workers) {
		return new ForkJoinPool(effectiveWorkers(workers));
	}

	/**
	 * Resolves a requested worker count: a negative request is a caller error, an explicit count is
	 * used as-is, and 0 means half the available processors. Half is the default because decoding is
	 * CPU-bound and the phases are full of short tasks: on a 24-core/32-thread machine, 32 workers
	 * cost ~30% more cpu time than 16 for the same wall clock, and more workers past that only add
	 * handoff and cache pressure.
	 */
	static int effectiveWorkers(int workers) {
		if (workers < 0) {
			throw new IllegalArgumentException("workers must be >= 0, was " + workers);
		}
		return workers > 0 ? workers : Math.max(1, Runtime.getRuntime().availableProcessors() / 2);
	}

	/**
	 * True when scheduling {@code items} work units across {@code workers} threads is likely to pay
	 * for itself. Below two units there is nothing to split, and a pool with more threads than work
	 * units only adds handoff overhead.
	 */
	static boolean worthRunning(int workers, int items) {
		return items > 1 && workers > 1;
	}

	/**
	 * Runs {@code body} for every index in {@code [0, items)} on a pool of {@code workers} threads,
	 * or inline when there is nothing to split. Blocks until all items are done and rethrows the
	 * first exception thrown by any item.
	 */
	public static void forEach(int workers, int items, IntConsumer body) {
		if (!worthRunning(effectiveWorkers(workers), items)) {
			for (int i = 0; i < items; i++) {
				body.accept(i);
			}
			return;
		}
		Runnable work = () -> IntStream.range(0, items).parallel().forEach(body);
		try (ForkJoinPool pool = new ForkJoinPool(effectiveWorkers(workers))) {
			pool.submit(work).join();
		} catch (CompletionException e) {
			throw unwrap(e);
		}
	}

	/**
	 * Runs {@code body} for every index in {@code [0, items)} on a caller-owned pool, one task per
	 * item, and blocks until all of them are done. The pool is never closed here.
	 *
	 * <p>Two wait strategies, because the caller may or may not be one of the pool's own threads:
	 *
	 * <ul>
	 * <li>A pool worker joins its tasks, which makes it help with whatever else is queued. Blocking
	 * without helping could deadlock: every worker could be waiting for tasks that no thread is
	 * left to run.</li>
	 * <li>Anyone else (a virtual thread driving one file, say) waits on a latch. It has no work of
	 * its own to contribute, and joining a task from outside the pool polls on a 100 ms park, which
	 * would add up across the per-file barriers.</li>
	 * </ul>
	 *
	 * <p>The first exception thrown by any item is rethrown after all items have finished, so one
	 * bad segment does not abandon the tasks already in flight.
	 */
	public static void forEach(ForkJoinPool pool, int items, IntConsumer body) {
		if (pool == null || pool.getParallelism() <= 1) {
			forEach(0, items, body);
			return;
		}
		if (!worthRunning(pool.getParallelism(), items)) {
			for (int i = 0; i < items; i++) {
				body.accept(i);
			}
			return;
		}
		if (Thread.currentThread() instanceof ForkJoinWorkerThread worker && worker.getPool() == pool) {
			runOnWorker(pool, items, body);
		} else {
			runFromOutsidePool(pool, items, body);
		}
	}

	/**
	 * Like {@link #forEach(ForkJoinPool, int, IntConsumer)} when {@code pool} is supplied, and like
	 * {@link #forEach(int, int, IntConsumer)} when it is not. Lets a caller hand down an optional
	 * shared pool without branching at every phase.
	 */
	public static void forEach(ForkJoinPool pool, int workers, int items, IntConsumer body) {
		if (pool == null) {
			forEach(workers, items, body);
		} else {
			forEach(pool, items, body);
		}
	}

	/** Submits one task per item and joins them, helping with other queued work while waiting. */
	private static void runOnWorker(ForkJoinPool pool, int items, IntConsumer body) {
		List<ForkJoinTask<Void>> tasks = new ArrayList<>(items);
		for (int i = 0; i < items; i++) {
			final int item = i;
			tasks.add(pool.submit(() -> body.accept(item), (Void) null));
		}
		Throwable first = null;
		for (ForkJoinTask<Void> task : tasks) {
			task.quietlyJoin();
			Throwable failure = task.getException();
			if (first == null && failure != null) {
				first = failure;
			}
		}
		if (first != null) {
			throw rethrow(first);
		}
	}

	/** Submits one task per item and waits on a latch, so a virtual-thread caller can unmount. */
	private static void runFromOutsidePool(ForkJoinPool pool, int items, IntConsumer body) {
		CountDownLatch done = new CountDownLatch(items);
		AtomicReference<Throwable> failure = new AtomicReference<>();
		for (int i = 0; i < items; i++) {
			final int item = i;
			pool.execute(() -> {
				try {
					body.accept(item);
				} catch (Throwable t) {
					failure.compareAndSet(null, t);
				} finally {
					done.countDown();
				}
			});
		}
		try {
			done.await();
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("Interrupted while waiting for " + items + " tasks", e);
		}
		Throwable first = failure.get();
		if (first != null) {
			throw rethrow(first);
		}
	}

	static RuntimeException unwrap(CompletionException e) {
		return e.getCause() instanceof RuntimeException cause ? cause : e;
	}

	private static RuntimeException rethrow(Throwable t) {
		if (t instanceof RuntimeException cause) {
			return cause;
		}
		if (t instanceof Error error) {
			throw error;
		}
		return new IllegalStateException("Parallel task failed", t);
	}
}
