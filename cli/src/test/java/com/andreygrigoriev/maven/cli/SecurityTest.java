package com.andreygrigoriev.maven.cli;

import static com.andreygrigoriev.maven.cli.InsightsTest.CRITICAL_VECTOR;
import static com.andreygrigoriev.maven.cli.InsightsTest.REPO;
import static com.andreygrigoriev.maven.cli.InsightsTest.metadataUrl;
import static org.assertj.core.api.Assertions.assertThat;

import com.andreygrigoriev.maven.model.MavenCoordinate;
import com.andreygrigoriev.maven.pom.InMemoryPomFetcher;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class SecurityTest {

  private static final String ADVISORY =
      """
      {"vulns":[
        {"id":"GHSA-crit","summary":"bad","severity":[{"type":"CVSS_V3","score":"%s"}],
         "affected":[{"package":{"ecosystem":"Maven","name":"org.example:lib"},
           "ranges":[{"type":"ECOSYSTEM","events":[{"introduced":"0"},{"fixed":"1.2"}]}]}]},
        {"id":"GHSA-gone","withdrawn":"2024-01-01T00:00:00Z"},
        {"id":"GHSA-word","database_specific":{"severity":"MODERATE"}}
      ]}
      """
          .formatted(CRITICAL_VECTOR);

  private static Security security(FakeWeb web) {
    return new Security(web, new MavenRepository(REPO, web, InMemoryPomFetcher.fromXml(List.of())));
  }

  @Test
  void scoresAdvisoriesAndVerifiesTheFix() {
    FakeWeb web =
        new FakeWeb()
            .get(
                metadataUrl("org.example", "lib"),
                FakeWeb.metadata("1.0", "1.1", "1.2", "1.3", "2.0-RC1"))
            .osv(
                body ->
                    body.contains("\"1.0\"") || body.contains("\"1.1\"")
                        ? ADVISORY
                        : "{\"vulns\":[]}");
    Security.Assessment a = security(web).scan(MavenCoordinate.of("org.example", "lib", "1.0"));
    assertThat(a.status()).isEqualTo(Security.Status.VULNERABLE);
    assertThat(a.maxSeverity()).isEqualTo(Security.Severity.CRITICAL);
    assertThat(a.vulnerabilities())
        .extracting(Security.Vulnerability::id)
        .containsExactly("GHSA-crit", "GHSA-word");
    assertThat(a.ids(Security.Severity.MEDIUM)).containsExactly("GHSA-word");
    assertThat(a.fixedInVersion()).isEqualTo("1.2");
    assertThat(a.recommendation()).isEqualTo("URGENT: Update immediately to 1.2");
  }

  @Test
  void anUnverifiableFixIsNotReported() {
    FakeWeb web =
        new FakeWeb()
            .get(metadataUrl("org.example", "lib"), FakeWeb.metadata("1.0", "1.2"))
            .osv(_ -> ADVISORY);
    Security.Assessment a = security(web).scan(MavenCoordinate.of("org.example", "lib", "1.0"));
    assertThat(a.fixedInVersion()).isNull();
    assertThat(a.recommendation()).contains("no verified fixed version");
  }

  @Test
  void aFailedQueryIsUnknownNotClean() {
    FakeWeb web = new FakeWeb().osv(_ -> "not json");
    Security.Assessment a = security(web).scan(MavenCoordinate.of("org.example", "lib", "1.0"));
    assertThat(a.status()).isEqualTo(Security.Status.UNKNOWN);
  }

  @Test
  void anIncompleteResponseIsUnknown() {
    FakeWeb web = new FakeWeb().osv(_ -> "{\"vulns\":[],\"next_page_token\":\"x\"}");
    assertThat(security(web).scan(MavenCoordinate.of("org.example", "lib", "1.0")).status())
        .isEqualTo(Security.Status.UNKNOWN);
  }

  @Test
  void theBatchPrefilterSkipsCleanVersions() {
    FakeWeb web =
        new FakeWeb()
            .osvBatch(_ -> "{\"results\":[{},{\"vulns\":[{\"id\":\"GHSA-word\"}]}]}")
            .osv(_ -> ADVISORY);
    Map<String, Security.Assessment> results =
        security(web)
            .scanAll(
                List.of(
                    MavenCoordinate.of("org.example", "clean", "1.0"),
                    MavenCoordinate.of("org.example", "lib", "1.0")));
    assertThat(results.get("org.example:clean:1.0").status()).isEqualTo(Security.Status.OK);
    assertThat(results.get("org.example:lib:1.0").status()).isEqualTo(Security.Status.VULNERABLE);
    assertThat(web.requests.stream().filter(r -> r.contains("/v1/query ")))
        .singleElement()
        .asString()
        .contains("org.example:lib");
  }

  @Test
  void severityThresholdsFollowCvss() {
    assertThat(Security.Severity.fromCvss(9.0)).isEqualTo(Security.Severity.CRITICAL);
    assertThat(Security.Severity.fromCvss(7.0)).isEqualTo(Security.Severity.HIGH);
    assertThat(Security.Severity.fromCvss(4.0)).isEqualTo(Security.Severity.MEDIUM);
    assertThat(Security.Severity.fromCvss(0.1)).isEqualTo(Security.Severity.LOW);
    assertThat(Security.Severity.fromCvss(0)).isEqualTo(Security.Severity.UNKNOWN);
  }
}
