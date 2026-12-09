package com.andreygrigoriev.maven.cli;

import com.andreygrigoriev.maven.model.MavenCoordinate;
import com.andreygrigoriev.maven.pom.PomFetcher;
import com.andreygrigoriev.maven.util.MavenCoordinateParser;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

/**
 * Serves POMs from a repository-layout directory only: the CLI's disk cache, or a local Maven
 * repository such as {@code ~/.m2/repository}. Used with {@code --offline}.
 *
 * @author Andrey Grigoriev
 * @since 3.4.0
 */
final class OfflineCacheFetcher implements PomFetcher {

  private final Path directory;

  OfflineCacheFetcher(Path directory) {
    this.directory = directory;
  }

  @Override
  public Optional<String> fetch(MavenCoordinate coordinate) {
    MavenCoordinateParser.validateRepositoryCoordinate(coordinate);
    Path file = directory.resolve(HttpPomFetcher.path(coordinate)).normalize();
    if (!file.startsWith(directory) || !Files.isRegularFile(file)) return Optional.empty();
    try {
      return Optional.of(Files.readString(file, StandardCharsets.UTF_8));
    } catch (IOException ex) {
      throw new UncheckedIOException(ex);
    }
  }
}
