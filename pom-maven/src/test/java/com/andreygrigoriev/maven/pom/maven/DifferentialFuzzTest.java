package com.andreygrigoriev.maven.pom.maven;

import static org.assertj.core.api.Assertions.assertThat;

import com.andreygrigoriev.maven.pom.InMemoryPomFetcher;
import com.andreygrigoriev.maven.pom.PomFetcher;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * Property-based differential test: random parent / BOM graphs with shared property names, random
 * management order, overrides, profiles, {@code project.*} expressions, type / classifier keys and
 * occasional import cycles, each resolved by the Maven oracle and the custom engine.
 *
 * <p>This is the test that would have caught P2 and P3 in the earlier custom resolver: both only
 * show up when property names and management keys collide across models in a particular order.
 *
 * <p>Reproduce a failure with {@code -Ddifferential.fuzz.seed=<seed> -Ddifferential.fuzz.cases=1};
 * run more cases with {@code -Ddifferential.fuzz.cases=<n>}.
 */
class DifferentialFuzzTest {

  private static final String[] PROPERTIES = {"lib.version", "shared", "bom.version", "x", "y"};
  private static final String[] ARTIFACTS = {"a", "b", "c", "d", "e"};

  @Test
  void randomPomGraphsResolveLikeMaven() {
    long base = Long.getLong("differential.fuzz.seed", 20261208L);
    int cases = Integer.getInteger("differential.fuzz.cases", 400);
    List<String> failures = new ArrayList<>();
    for (int i = 0; i < cases && failures.size() < 5; i++) {
      long seed = base + i;
      Graph graph = new Graph(new Random(seed));
      PomFetcher fetcher = InMemoryPomFetcher.fromXml(graph.repository);
      List<String> differences =
          Differential.compare(
              Differential.maven(graph.root, fetcher), Differential.custom(graph.root, fetcher));
      if (!differences.isEmpty()) {
        failures.add(
            "seed "
                + seed
                + ":\n  "
                + String.join("\n  ", differences)
                + "\n--- root\n"
                + graph.root
                + "\n--- repository\n"
                + String.join("\n", graph.repository));
      }
    }
    assertThat(failures).isEmpty();
  }

  /** A random root POM plus the parents and BOMs it can reach. */
  private static final class Graph {
    private final Random random;
    private final List<String> repository = new ArrayList<>();
    private final String root;

    Graph(Random random) {
      this.random = random;
      int bomCount = random.nextInt(4);
      int parentDepth = random.nextInt(3);
      // Parents form a chain p0 <- p1 <- ...; BOMs may have their own parent "bp".
      for (int level = 0; level < parentDepth; level++) {
        String parent = level + 1 < parentDepth ? parentRef("p" + (level + 1), "1") : "";
        repository.add(model("p" + level, "1", parent, bomCount, true));
      }
      boolean bomParent = random.nextBoolean();
      if (bomParent) repository.add(model("bp", "1", "", 0, true));
      for (int b = 0; b < bomCount; b++) {
        for (String version : new String[] {"1", "2"}) {
          String parent = bomParent && random.nextBoolean() ? parentRef("bp", "1") : "";
          repository.add(model("bom" + b, version, parent, bomCount, true));
        }
      }
      String parent = parentDepth > 0 ? parentRef("p0", "1") : "";
      root = model("app", "1", parent, bomCount, false);
    }

    private String model(
        String artifactId, String version, String parent, int bomCount, boolean pom) {
      StringBuilder xml = new StringBuilder("<project><modelVersion>4.0.0</modelVersion>");
      xml.append(parent);
      if (parent.isEmpty() || random.nextBoolean()) xml.append("<groupId>g</groupId>");
      xml.append("<artifactId>").append(artifactId).append("</artifactId>");
      if (parent.isEmpty() || random.nextBoolean()) {
        xml.append("<version>").append(version).append("</version>");
      }
      if (pom) xml.append("<packaging>pom</packaging>");
      xml.append("<properties>").append(properties()).append("</properties>");
      xml.append("<dependencyManagement><dependencies>");
      int entries = random.nextInt(5);
      for (int i = 0; i < entries; i++) {
        if (bomCount > 0 && random.nextInt(3) == 0) {
          xml.append(bomImport(bomCount));
        } else {
          xml.append(dependency(true));
        }
      }
      xml.append("</dependencies></dependencyManagement>");
      if (!pom || random.nextInt(4) == 0) {
        xml.append("<dependencies>");
        int dependencies = 1 + random.nextInt(4);
        for (int i = 0; i < dependencies; i++) xml.append(dependency(random.nextBoolean()));
        xml.append("</dependencies>");
      }
      if (random.nextInt(4) == 0) {
        xml.append("<profiles><profile><id>default</id>")
            .append("<activation><activeByDefault>true</activeByDefault></activation>")
            .append("<properties>")
            .append(properties())
            .append("</properties><dependencyManagement><dependencies>")
            .append(dependency(true))
            .append("</dependencies></dependencyManagement></profile></profiles>");
      }
      return xml.append("</project>").toString();
    }

    private String properties() {
      StringBuilder xml = new StringBuilder();
      for (String name : PROPERTIES) {
        if (random.nextInt(3) != 0) continue;
        xml.append('<')
            .append(name)
            .append('>')
            .append(value())
            .append("</")
            .append(name)
            .append('>');
      }
      return xml.toString();
    }

    private String value() {
      return switch (random.nextInt(9)) {
        case 0, 1 -> "${" + PROPERTIES[random.nextInt(PROPERTIES.length)] + "}";
        case 2 -> "${project.version}";
        case 3 -> "${project.version}." + random.nextInt(3);
        case 4 -> random.nextInt(4) == 0 ? "${undefined}" : "${project.parent.version}";
        default -> String.valueOf(1 + random.nextInt(9));
      };
    }

    private String dependency(boolean withVersion) {
      StringBuilder xml = new StringBuilder("<dependency><groupId>");
      xml.append(random.nextInt(8) == 0 ? "${project.groupId}" : "g");
      xml.append("</groupId><artifactId>")
          .append(ARTIFACTS[random.nextInt(ARTIFACTS.length)])
          .append("</artifactId>");
      if (withVersion) xml.append("<version>").append(value()).append("</version>");
      switch (random.nextInt(8)) {
        case 0 -> xml.append("<type>test-jar</type>");
        case 1 -> xml.append("<classifier>tests</classifier>");
        default -> {
          // plain jar
        }
      }
      return xml.append("</dependency>").toString();
    }

    private String bomImport(int bomCount) {
      String version =
          switch (random.nextInt(10)) {
            case 0 -> "";
            case 1, 2, 3, 4 -> "<version>${bom.version}</version>";
            default -> "<version>" + (1 + random.nextInt(2)) + "</version>";
          };
      return "<dependency><groupId>g</groupId><artifactId>bom"
          + random.nextInt(bomCount)
          + "</artifactId>"
          + version
          + "<type>pom</type><scope>import</scope></dependency>";
    }

    private static String parentRef(String artifactId, String version) {
      return "<parent><groupId>g</groupId><artifactId>"
          + artifactId
          + "</artifactId><version>"
          + version
          + "</version></parent>";
    }
  }
}
