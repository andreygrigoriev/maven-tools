package com.andreygrigoriev.maven.pom.maven;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Runs every synthetic fixture (one per behavior the earlier custom resolver got wrong, see {@code
 * docs/design/custom-pom-resolver.md} section 4) through the Maven oracle and the custom engine.
 *
 * <p>A fixture passes when both engines agree on everything {@link Differential} compares and both
 * meet the fixture's pinned expectations. A fixture with an {@code intended-difference} section
 * documents a deliberate divergence; only the custom engine is checked there.
 */
class DifferentialFixtureTest {

  static Stream<Fixture> fixtures() throws IOException, URISyntaxException {
    Path directory = Path.of(DifferentialFixtureTest.class.getResource("/differential").toURI());
    try (Stream<Path> files = Files.list(directory)) {
      return files
          .filter(f -> f.toString().endsWith(".txt"))
          .sorted()
          .map(Fixture::read)
          .toList()
          .stream();
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("fixtures")
  void customEngineAgreesWithMaven(Fixture fixture) {
    Differential.Outcome maven = Differential.maven(fixture.pom(), fixture.fetcher());
    Differential.Outcome custom = Differential.custom(fixture.pom(), fixture.fetcher());

    assertThat(fixture.check(custom)).as("custom engine expectations").isEmpty();
    if (fixture.intendedDifference() != null) {
      return;
    }
    assertThat(fixture.check(maven)).as("Maven oracle expectations").isEmpty();
    List<String> differences = Differential.compare(maven, custom);
    assertThat(differences)
        .as(
            "differences between Maven and the custom engine for %s (%s)",
            fixture.name(), fixture.description())
        .isEmpty();
  }
}
