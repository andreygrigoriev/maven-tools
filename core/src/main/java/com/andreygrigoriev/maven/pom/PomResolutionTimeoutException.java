package com.andreygrigoriev.maven.pom;

/**
 * A POM resolution ran out of its time budget, or its thread was interrupted. Fetched parents and
 * BOMs stay cached, so a retry continues where this one stopped.
 *
 * @author Arvind Menon
 */
public final class PomResolutionTimeoutException extends IllegalStateException {
  private static final long serialVersionUID = 1L;

  public PomResolutionTimeoutException() {
    super("POM resolution exceeded its time budget");
  }
}
