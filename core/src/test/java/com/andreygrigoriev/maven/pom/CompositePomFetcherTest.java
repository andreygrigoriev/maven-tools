package com.andreygrigoriev.maven.pom;

import static org.assertj.core.api.Assertions.assertThat;

import com.andreygrigoriev.maven.model.MavenCoordinate;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class CompositePomFetcherTest {

  @Test
  void returnsFirstNonEmptyHit() {
    String modelA = "<project>a</project>";
    String modelB = "<project>b</project>";
    PomFetcher empty = coord -> Optional.empty();
    PomFetcher hitsA = coord -> Optional.of(modelA);
    PomFetcher hitsB = coord -> Optional.of(modelB);

    var composite = new CompositePomFetcher(List.of(empty, hitsA, hitsB));

    assertThat(composite.fetch(MavenCoordinate.of("g", "a", "1"))).contains(modelA);
  }

  @Test
  void returnsEmptyWhenAllFetchersReturnEmpty() {
    PomFetcher empty = coord -> Optional.empty();
    var composite = new CompositePomFetcher(List.of(empty, empty));

    assertThat(composite.fetch(MavenCoordinate.of("g", "a", "1"))).isEmpty();
  }

  @Test
  void preservesFetcherOrder() {
    String first = "<project>first</project>";
    String second = "<project>second</project>";
    PomFetcher firstFetcher = coord -> Optional.of(first);
    PomFetcher secondFetcher = coord -> Optional.of(second);

    var composite = new CompositePomFetcher(List.of(firstFetcher, secondFetcher));

    assertThat(composite.fetch(MavenCoordinate.of("g", "a", "1"))).contains(first);
  }
}
