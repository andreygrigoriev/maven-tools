package com.andreygrigoriev.maven.pom;

import com.andreygrigoriev.maven.model.MavenCoordinate;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Chains multiple {@link PomFetcher}s. Returns the first non-empty result for a given coordinate.
 * Typical use: {@code new CompositePomFetcher(List.of(localBundleFetcher, mavenCentralFetcher))} —
 * local POMs win, Maven Central is the fallback.
 *
 * @author Arvind Menon
 * @since 3.0.0
 */
public final class CompositePomFetcher implements PomFetcher {

  private final List<PomFetcher> fetchers;

  public CompositePomFetcher(List<PomFetcher> fetchers) {
    Objects.requireNonNull(fetchers, "fetchers must not be null");
    fetchers.forEach(f -> Objects.requireNonNull(f, "fetchers must not contain null elements"));
    this.fetchers = List.copyOf(fetchers);
  }

  @Override
  public Optional<String> fetch(MavenCoordinate coordinate) {
    for (PomFetcher fetcher : fetchers) {
      Optional<String> hit = fetcher.fetch(coordinate);
      if (hit.isPresent()) {
        return hit;
      }
    }
    return Optional.empty();
  }
}
