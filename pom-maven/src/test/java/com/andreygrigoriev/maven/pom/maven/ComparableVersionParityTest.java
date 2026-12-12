package com.andreygrigoriev.maven.pom.maven;

import static org.assertj.core.api.Assertions.assertThat;

import com.andreygrigoriev.maven.version.ComparableVersion;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * Holds core's copy of {@code ComparableVersion} to Maven's: canonical form and ordering must agree
 * on hand-picked edge cases and on random version strings.
 *
 * @author Andrey Grigoriev
 * @since 0.2.0
 */
class ComparableVersionParityTest {

  private static final List<String> EDGE_CASES =
      List.of(
          "1",
          "1.0",
          "1.0.0",
          "1-SNAPSHOT",
          "1.0-alpha-1",
          "1.0-a1",
          "1.0-beta2",
          "1.0-M3",
          "1.0-milestone-3",
          "1.0-RC1",
          "1.0-cr1",
          "1.0-ga",
          "1.0-final",
          "1.0.RELEASE",
          "1.0-sp1",
          "1.0-foo",
          "1.0-1",
          "1.0.1-jre",
          "33.4.0-android",
          "2.0.0-M1-groovy-4.0",
          "20040616",
          "1.2.3.4.5.6",
          "1.0-alpha.1.beta",
          "999999999999999999999",
          "1.0_01",
          "1..0",
          "-1",
          "v1.0",
          "1.0.0.Final",
          "3.0.0-beta-1-jdk11");

  @Test
  void edgeCasesAgree() {
    assertAgree(EDGE_CASES);
  }

  @Test
  void randomVersionsAgree() {
    Random random = new Random(20261210L);
    String[] tokens = {
      "0",
      "1",
      "2",
      "10",
      "007",
      "alpha",
      "a",
      "beta",
      "b",
      "milestone",
      "m",
      "rc",
      "cr",
      "snapshot",
      "SNAPSHOT",
      "ga",
      "final",
      "release",
      "sp",
      "jre",
      "android",
      "foo",
      "x"
    };
    String[] separators = {".", "-", "_", ""};
    List<String> versions = new ArrayList<>();
    for (int i = 0; i < 600; i++) {
      StringBuilder version = new StringBuilder(tokens[random.nextInt(4)]);
      int parts = random.nextInt(5);
      for (int p = 0; p < parts; p++) {
        version.append(separators[random.nextInt(separators.length)]);
        version.append(tokens[random.nextInt(tokens.length)]);
      }
      versions.add(version.toString());
    }
    assertAgree(versions);
  }

  private static void assertAgree(List<String> versions) {
    for (String version : versions) {
      assertThat(new ComparableVersion(version).getCanonical())
          .as("canonical form of %s", version)
          .isEqualTo(
              new org.apache.maven.artifact.versioning.ComparableVersion(version).getCanonical());
    }
    for (String left : versions) {
      for (String right : versions) {
        int ours =
            Integer.signum(new ComparableVersion(left).compareTo(new ComparableVersion(right)));
        int maven =
            Integer.signum(
                new org.apache.maven.artifact.versioning.ComparableVersion(left)
                    .compareTo(new org.apache.maven.artifact.versioning.ComparableVersion(right)));
        assertThat(ours).as("%s vs %s", left, right).isEqualTo(maven);
      }
    }
  }
}
