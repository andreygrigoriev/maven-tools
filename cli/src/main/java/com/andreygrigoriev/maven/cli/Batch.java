package com.andreygrigoriev.maven.cli;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.function.Function;

/**
 * Maps a function over a list on virtual threads with bounded concurrency, keeping input order. An
 * item whose function throws yields the exception's result from {@code onError}.
 *
 * @author Andrey Grigoriev
 * @since 0.2.0
 */
final class Batch {

  /** Concurrent requests per batch, as in the original server. */
  static final int CONCURRENCY = 10;

  private Batch() {}

  static <T, R> List<R> map(
      List<T> items, Function<T, R> function, Function<RuntimeException, R> onError) {
    // Results may be null (e.g. "no relocation"), so no List.of here.
    if (items.size() == 1) {
      List<R> one = new ArrayList<>(1);
      one.add(apply(items.getFirst(), function, onError));
      return one;
    }
    Semaphore permits = new Semaphore(CONCURRENCY);
    try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
      List<Future<R>> futures = new ArrayList<>(items.size());
      for (T item : items) {
        futures.add(
            executor.submit(
                () -> {
                  permits.acquire();
                  try {
                    return apply(item, function, onError);
                  } finally {
                    permits.release();
                  }
                }));
      }
      List<R> results = new ArrayList<>(items.size());
      for (Future<R> future : futures) {
        try {
          results.add(future.get());
        } catch (ExecutionException ex) {
          results.add(onError.apply(new IllegalStateException(ex.getCause())));
        } catch (InterruptedException ex) {
          Thread.currentThread().interrupt();
          throw new IllegalStateException("Interrupted", ex);
        }
      }
      return results;
    }
  }

  private static <T, R> R apply(
      T item, Function<T, R> function, Function<RuntimeException, R> onError) {
    try {
      return function.apply(item);
    } catch (RuntimeException ex) {
      return onError.apply(ex);
    }
  }
}
