package com.andreygrigoriev.maven.pom;

/**
 * Decides whether a failed parent or BOM fetch aborts resolution. By default a failure becomes a
 * warning and the model is treated as missing; a front end can escalate failures that would
 * otherwise produce silently wrong versions, such as rate limiting.
 *
 * @author Andrey Grigoriev
 * @since 3.4.0
 */
@FunctionalInterface
public interface FetchFailurePolicy {

  /** Records every fetch failure as a warning. */
  FetchFailurePolicy WARN = failure -> null;

  /**
   * Returns the exception to throw for a fetch failure, or null to record a warning and continue.
   *
   * @param failure what the fetcher threw
   * @return the exception to propagate, or null
   */
  RuntimeException escalate(RuntimeException failure);
}
