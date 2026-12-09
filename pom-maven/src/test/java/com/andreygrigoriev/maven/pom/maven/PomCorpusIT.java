package com.andreygrigoriev.maven.pom.maven;

import static org.assertj.core.api.Assertions.assertThat;

import com.andreygrigoriev.maven.model.MavenCoordinate;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * Real-POM differential corpus: every POM listed in {@code corpus/real-poms.txt} is resolved as a
 * root by the Maven oracle and the custom engine, and the two results must agree. Parents and
 * imported BOMs come from the local Maven repository, a download cache, or the remote repository.
 *
 * <p>Needs network access the first time (POMs are cached afterwards). Configure with {@code
 * -Dpom-corpus.repository}, {@code -Dpom-corpus.cache} and {@code -Dpom-corpus.local-repository}.
 */
class PomCorpusIT {

  @Test
  void realPomsResolveLikeMaven() throws IOException {
    CorpusFetcher fetcher =
        new CorpusFetcher(
            pathProperty("pom-corpus.local-repository"),
            Optional.ofNullable(pathProperty("pom-corpus.cache"))
                .orElse(Path.of(System.getProperty("user.home"), ".cache/maven-tools/pom-corpus")),
            System.getProperty("pom-corpus.repository", "https://repo.maven.apache.org/maven2/"));
    List<String> coordinates = corpus();
    List<String> disagreements = new ArrayList<>();
    List<String> unavailable = new ArrayList<>();
    for (String line : coordinates) {
      String[] parts = line.split(":");
      MavenCoordinate coordinate = MavenCoordinate.of(parts[0], parts[1], parts[2]);
      Optional<String> root = fetcher.fetch(coordinate);
      if (root.isEmpty()) {
        unavailable.add(line);
        continue;
      }
      List<String> differences =
          Differential.compare(
              Differential.maven(root.get(), fetcher), Differential.custom(root.get(), fetcher));
      if (!differences.isEmpty()) {
        disagreements.add(line + ":\n  " + String.join("\n  ", differences));
      }
    }
    int resolved = coordinates.size() - unavailable.size();
    System.out.printf(
        "POM corpus: %d resolved, %d disagreements (%.1f%%), %d unavailable %s, %d downloads%n",
        resolved,
        disagreements.size(),
        resolved == 0 ? 0.0 : 100.0 * disagreements.size() / resolved,
        unavailable.size(),
        unavailable,
        fetcher.downloads());
    assertThat(resolved).as("corpus POMs that could be fetched").isPositive();
    assertThat(disagreements).isEmpty();
  }

  private static List<String> corpus() throws IOException {
    try (InputStream in = PomCorpusIT.class.getResourceAsStream("/corpus/real-poms.txt")) {
      return new String(in.readAllBytes(), StandardCharsets.UTF_8)
          .lines()
          .map(String::strip)
          .filter(line -> !line.isEmpty() && !line.startsWith("#"))
          .toList();
    }
  }

  private static Path pathProperty(String name) {
    String value = System.getProperty(name);
    return value == null || value.isBlank() ? null : Path.of(value);
  }
}
