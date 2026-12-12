package com.andreygrigoriev.maven.cli;

import static com.andreygrigoriev.maven.cli.InsightsTest.REPO;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.andreygrigoriev.maven.model.MavenCoordinate;
import com.andreygrigoriev.maven.pom.InMemoryPomFetcher;
import java.util.List;
import org.junit.jupiter.api.Test;

class TransitiveScanTest {

  private static final String GRAPH_URL =
      "https://api.deps.dev/v3/systems/maven/packages/org.example%3Aapp/versions/1.0:dependencies";

  /** app -> web -> core, and app -> core directly; core is vulnerable. */
  private static final String GRAPH =
      """
      {"nodes":[
        {"versionKey":{"system":"MAVEN","name":"org.example:app","version":"1.0"},"relation":"SELF"},
        {"versionKey":{"system":"MAVEN","name":"org.example:web","version":"2.0"}},
        {"versionKey":{"system":"MAVEN","name":"org.example:core","version":"3.0"}},
        {"versionKey":{"system":"MAVEN","name":"org.example:shaded","version":"1"},"bundled":true}
      ],
      "edges":[{"toNode":1},{"fromNode":1,"toNode":2},{"toNode":2},{"fromNode":2,"toNode":3}]}
      """;

  private static TransitiveScan scan(FakeWeb web) {
    MavenRepository repository =
        new MavenRepository(REPO, web, InMemoryPomFetcher.fromXml(List.of()));
    return new TransitiveScan(web, new Security(web, repository));
  }

  @Test
  @SuppressWarnings("unchecked")
  void reportsTheShortestPathToAVulnerableTransitive() {
    FakeWeb web =
        new FakeWeb()
            .get(GRAPH_URL, GRAPH)
            .osv(
                body ->
                    body.contains("org.example:core")
                        ? "{\"vulns\":[{\"id\":\"GHSA-core\",\"database_specific\":{\"severity\":\"HIGH\"}}]}"
                        : "{}");
    Tree result = scan(web).scan(List.of(MavenCoordinate.of("org.example", "app", "1.0")), true);
    Tree summary = (Tree) result.get("summary");
    assertThat(summary)
        .containsEntry("rootsResolved", 1)
        .containsEntry("transitiveNodes", 2)
        .containsEntry("nodesScanned", 3)
        .containsEntry("vulnerableCount", 1)
        .containsEntry("worstSeverity", Security.Severity.HIGH);
    @SuppressWarnings("unchecked")
    Tree finding = ((List<Tree>) result.get("findings")).getFirst();
    assertThat(finding)
        .containsEntry("artifactId", "core")
        .containsEntry("relation", "TRANSITIVE")
        .containsEntry("highIds", List.of("GHSA-core"));
    @SuppressWarnings("unchecked")
    Tree introduced = ((List<Tree>) finding.get("introducedBy")).getFirst();
    assertThat(introduced.get("path"))
        .isEqualTo(List.of("org.example:app:1.0", "org.example:core:3.0"));
    assertThat((List<Object>) result.get("warnings")).contains(TransitiveScan.ACCURACY_CAVEAT);
  }

  @Test
  void aMissingGraphIsReportedAsUnresolved() {
    FakeWeb web = new FakeWeb().get(GRAPH_URL, GRAPH).osv(_ -> "{}");
    Tree result =
        scan(web)
            .scan(
                List.of(
                    MavenCoordinate.of("org.example", "app", "1.0"),
                    MavenCoordinate.of("org.example", "missing", "1.0")),
                false);
    @SuppressWarnings("unchecked")
    Tree unresolved = ((List<Tree>) result.get("unresolvedRoots")).getFirst();
    assertThat(unresolved)
        .containsEntry("root", "org.example:missing:1.0")
        .containsEntry("reason", "NOT_FOUND");
    assertThat((Tree) result.get("summary")).containsEntry("nodesScanned", 2);
  }

  @Test
  void noGraphAtAllIsAnErrorNotACleanResult() {
    assertThatThrownBy(
            () -> scan(new FakeWeb()).scan(List.of(MavenCoordinate.of("a", "b", "1")), true))
        .hasMessageContaining("not a clean result");
  }
}
