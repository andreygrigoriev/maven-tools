package com.andreygrigoriev.maven.cli;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.andreygrigoriev.maven.model.MavenCoordinate;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class OfflineCacheFetcherTest {

  @TempDir Path repository;

  @Test
  void readsRepositoryLayout() throws IOException {
    Path pom = repository.resolve("org/example/lib/1.0/lib-1.0.pom");
    Files.createDirectories(pom.getParent());
    Files.writeString(pom, "<project/>");
    OfflineCacheFetcher fetcher = new OfflineCacheFetcher(repository);
    assertThat(fetcher.fetch(MavenCoordinate.of("org.example", "lib", "1.0")))
        .contains("<project/>");
    assertThat(fetcher.fetch(MavenCoordinate.of("org.example", "lib", "2.0"))).isEmpty();
  }

  @Test
  void refusesTraversal() {
    OfflineCacheFetcher fetcher = new OfflineCacheFetcher(repository);
    assertThatThrownBy(() -> fetcher.fetch(MavenCoordinate.of("..", "..", "1")))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void httpFetcherRejectsNonHttpRepositories() {
    assertThatThrownBy(
            () -> new HttpPomFetcher("file:///etc", null, java.time.Duration.ofSeconds(1)))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
