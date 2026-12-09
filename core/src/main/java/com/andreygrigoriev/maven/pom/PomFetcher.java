package com.andreygrigoriev.maven.pom;

import com.andreygrigoriev.maven.model.MavenCoordinate;
import java.util.Optional;

/**
 * Resolves a Maven coordinate to the raw XML of its POM. Implementations fetch it from Maven
 * Central, a sideloaded bundle or a cache. Returns an empty {@link Optional} for any coordinate
 * that cannot be fetched; the resolver records that as a warning rather than an error.
 *
 * <p>Returning XML rather than a parsed model keeps this interface independent of any model
 * library: each resolver engine parses with its own reader, and the fetch path can serve the cached
 * response body unchanged.
 *
 * @author Arvind Menon
 * @since 3.0.0
 */
@FunctionalInterface
public interface PomFetcher {

  /**
   * Fetches the POM XML for a coordinate.
   *
   * @param coordinate the {@code groupId:artifactId:version} to fetch
   * @return the raw POM XML, or empty when it is not available
   */
  Optional<String> fetch(MavenCoordinate coordinate);
}
