package com.andreygrigoriev.maven.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.andreygrigoriev.maven.model.MavenCoordinate;
import com.andreygrigoriev.maven.pom.InMemoryPomFetcher;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import org.junit.jupiter.api.Test;

class InsightsTest {

  static final String REPO = "https://repo.test/";
  static final String CRITICAL_VECTOR = "CVSS:3.1/AV:N/AC:L/PR:N/UI:N/S:U/C:H/I:H/A:H";

  static String daysAgo(long days) {
    return DateTimeFormatter.RFC_1123_DATE_TIME.format(
        ZonedDateTime.now(ZoneOffset.UTC).minusDays(days));
  }

  static String pomUrl(String g, String a, String v) {
    return REPO + g.replace('.', '/') + "/" + a + "/" + v + "/" + a + "-" + v + ".pom";
  }

  static String metadataUrl(String g, String a) {
    return REPO + g.replace('.', '/') + "/" + a + "/maven-metadata.xml";
  }

  private static Insights insights(FakeWeb web, List<String> poms) {
    MavenRepository repository = new MavenRepository(REPO, web, InMemoryPomFetcher.fromXml(poms));
    return new Insights(repository, new Security(web, repository));
  }

  private static Insights insights(FakeWeb web) {
    return insights(web, List.of());
  }

  @Test
  void latestReportsEachStageNewerThanTheLatestStable() {
    FakeWeb web =
        new FakeWeb()
            .get(
                metadataUrl("org.example", "lib"),
                FakeWeb.metadata("1.0", "1.1-RC1", "1.1", "2.0-M1", "2.0-alpha1", "1.2-beta1"));
    Tree tree = insights(web).latest("org.example:lib", Insights.Stability.PREFER_STABLE);
    assertThat(tree)
        .containsEntry("status", "success")
        .containsEntry("latest", "1.1")
        .containsEntry("latestStable", "1.1")
        .containsEntry("latestMilestone", "2.0-M1")
        .containsEntry("latestAlpha", "2.0-alpha1")
        .containsEntry("latestBeta", "1.2-beta1")
        .containsEntry("totalVersions", 6)
        .containsEntry("stableVersions", 2)
        .doesNotContainKey("latestRc");
  }

  @Test
  void latestOfAnUnknownArtifactIsNotFound() {
    assertThat(insights(new FakeWeb()).latest("org.example:none", Insights.Stability.ALL))
        .containsEntry("status", "not_found");
  }

  @Test
  void latestFallsBackToAPreReleaseOnlyWhenPreferringStable() {
    FakeWeb web = new FakeWeb().get(metadataUrl("org.example", "lib"), FakeWeb.metadata("1.0-RC1"));
    assertThat(insights(web).latest("org.example:lib", Insights.Stability.PREFER_STABLE))
        .containsEntry("latest", "1.0-RC1");
    assertThat(insights(web).latest("org.example:lib", Insights.Stability.STABLE_ONLY))
        .containsEntry("status", "no_stable_version");
  }

  @Test
  void latestReportsARelocation() {
    String moved =
        """
        <project><groupId>old</groupId><artifactId>lib</artifactId><version>2.0</version>
          <distributionManagement><relocation><groupId>new.group</groupId>
            <message>moved</message></relocation></distributionManagement></project>
        """;
    FakeWeb web =
        new FakeWeb()
            .get(metadataUrl("old", "lib"), FakeWeb.metadata("1.0", "2.0"))
            .get(metadataUrl("new.group", "lib"), FakeWeb.metadata("3.0", "3.1-RC1"));
    Tree relocation =
        (Tree)
            insights(web, List.of(moved))
                .latest("old:lib", Insights.Stability.ALL)
                .get("relocation");
    assertThat(relocation)
        .containsEntry("coordinate", "new.group:lib")
        .containsEntry("latestVersion", "3.0")
        .containsEntry("message", "moved");
  }

  @Test
  void existsChecksThePublishedVersions() {
    FakeWeb web = new FakeWeb().get(metadataUrl("org.example", "lib"), FakeWeb.metadata("1.0"));
    assertThat(insights(web).exists("org.example:lib:1.0")).containsEntry("exists", true);
    assertThat(insights(web).exists("org.example:lib:2.0-RC1"))
        .containsEntry("exists", false)
        .containsEntry("versionType", "rc")
        .containsEntry("stable", false);
  }

  @Test
  void compareKeepsVariantAndPrefersStableForAStableCurrentVersion() {
    FakeWeb web =
        new FakeWeb()
            .get(
                metadataUrl("com.google.guava", "guava"),
                FakeWeb.metadata("31.0-jre", "33.0-android", "33.0-jre", "34.0-rc1-jre"));
    Tree result =
        insights(web)
            .compare(
                List.of("com.google.guava:guava:31.0-jre"),
                Insights.Stability.PREFER_STABLE,
                false);
    @SuppressWarnings("unchecked")
    Tree guava = ((List<Tree>) result.get("dependencies")).getFirst();
    assertThat(guava)
        .containsEntry("latestVersion", "33.0-jre")
        .containsEntry("updateType", "major")
        .containsEntry("updateAvailable", true)
        .containsEntry("docsQuery", "guava migration guide breaking changes");
    assertThat((Tree) result.get("updateSummary")).containsEntry("majorUpdates", 1);
  }

  @Test
  void compareOffersASameMajorFallbackForStableOnly() {
    FakeWeb web =
        new FakeWeb().get(metadataUrl("org.example", "lib"), FakeWeb.metadata("1.0", "1.4", "2.0"));
    Tree result =
        insights(web)
            .compare(List.of("org.example:lib:1.0"), Insights.Stability.STABLE_ONLY, false);
    @SuppressWarnings("unchecked")
    Tree lib = ((List<Tree>) result.get("dependencies")).getFirst();
    assertThat((Tree) lib.get("sameMajorStableFallback"))
        .containsEntry("version", "1.4")
        .containsEntry("updateType", "minor");
  }

  @Test
  void ageClassifiesTheLatestRelease() {
    FakeWeb web =
        new FakeWeb()
            .get(metadataUrl("org.example", "lib"), FakeWeb.metadata("1.0"))
            .published(pomUrl("org.example", "lib", "1.0"), daysAgo(400));
    Tree tree = insights(web).age("org.example:lib", 365);
    assertThat(tree)
        .containsEntry("ageClassification", "aging")
        .containsEntry("ageDescription", "Released 1 year ago")
        .containsEntry("docsQuery", "lib modern usage best practices");
    assertThat((String) tree.get("recommendation"))
        .startsWith("Exceeds specified age threshold of 365 days - ");
  }

  @Test
  void releasePatternsMeasureCadence() {
    FakeWeb web =
        new FakeWeb()
            .get(metadataUrl("org.example", "lib"), FakeWeb.metadata("1.0", "1.1", "1.2", "1.3"))
            .published(pomUrl("org.example", "lib", "1.3"), daysAgo(5))
            .published(pomUrl("org.example", "lib", "1.2"), daysAgo(15))
            .published(pomUrl("org.example", "lib", "1.1"), daysAgo(25))
            .published(pomUrl("org.example", "lib", "1.0"), daysAgo(35));
    Tree tree = insights(web).releasePatterns("org.example:lib", 24);
    assertThat(tree)
        .containsEntry("versionsAnalyzed", 4)
        .containsEntry("averageDaysBetweenReleases", 10.0)
        .containsEntry("releaseVelocity", 3.0)
        .containsEntry("maintenanceLevel", "active")
        .containsEntry("releaseConsistency", "very_consistent")
        .containsEntry("nextReleasePrediction", "Expected within the next week");
  }

  @Test
  @SuppressWarnings("unchecked")
  void healthScoresSecurityAndLicenses() {
    String pom =
        """
        <project><groupId>org.example</groupId><artifactId>lib</artifactId><version>1.0</version>
          <licenses><license><name>GNU General Public License v3</name></license></licenses>
        </project>
        """;
    FakeWeb web =
        new FakeWeb()
            .get(metadataUrl("org.example", "lib"), FakeWeb.metadata("1.0", "1.1"))
            .published(pomUrl("org.example", "lib", "1.1"), daysAgo(10))
            .published(pomUrl("org.example", "lib", "1.0"), daysAgo(100))
            .osv(
                body ->
                    body.contains("\"1.0\"")
                        ? "{\"vulns\":[{\"id\":\"GHSA-1\",\"severity\":[{\"type\":\"CVSS_V3\","
                            + "\"score\":\""
                            + CRITICAL_VECTOR
                            + "\"}]}]}"
                        : "{}");
    Tree tree =
        insights(web, List.of(pom))
            .health(
                List.of("org.example:lib:1.0"), null, Insights.Stability.PREFER_STABLE, true, true);
    @SuppressWarnings("unchecked")
    Tree lib = ((List<Tree>) tree.get("dependencies")).getFirst();
    // freshness 100, maintenance 85 (2 releases in 6 months), security 60, license 30
    assertThat(lib)
        .containsEntry("dependency", "org.example:lib:1.0")
        .containsEntry("healthScore", 75)
        .containsEntry("updateType", "minor")
        .containsEntry("currentVersionAgeDays", 100L);
    assertThat(tree).containsEntry("overallHealth", "good");
    assertThat((List<Object>) tree.get("recommendations"))
        .contains("URGENT: 1 dependencies have security vulnerabilities")
        .contains("Review 1 dependencies with copyleft licenses");
  }

  @Test
  void licensesAreCategorized() {
    assertThat(Insights.LicenseCategory.of("Apache License, Version 2.0"))
        .isEqualTo(Insights.LicenseCategory.PERMISSIVE);
    assertThat(Insights.LicenseCategory.of("Eclipse Public License 2.0"))
        .isEqualTo(Insights.LicenseCategory.WEAK_COPYLEFT);
    assertThat(Insights.LicenseCategory.of("GNU Lesser General Public License"))
        .isEqualTo(Insights.LicenseCategory.WEAK_COPYLEFT);
    assertThat(Insights.LicenseCategory.of("GNU Affero GPL"))
        .isEqualTo(Insights.LicenseCategory.STRONG_COPYLEFT);
    assertThat(Insights.LicenseCategory.of("Proprietary"))
        .isEqualTo(Insights.LicenseCategory.UNKNOWN);
  }

  @Test
  void licensesComeFromTheNearestParentThatDeclaresThem() {
    String child =
        """
        <project><parent><groupId>org.example</groupId><artifactId>parent</artifactId>
          <version>1</version></parent><artifactId>lib</artifactId><version>1.0</version></project>
        """;
    String parent =
        """
        <project><groupId>org.example</groupId><artifactId>parent</artifactId><version>1</version>
          <licenses><license><name>MIT</name><url>https://mit</url></license></licenses></project>
        """;
    MavenRepository repository =
        new MavenRepository(
            REPO, new FakeWeb(), InMemoryPomFetcher.fromXml(List.of(child, parent)));
    assertThat(repository.licenses(MavenCoordinate.of("org.example", "lib", "1.0")))
        .containsExactly(new MavenRepository.License("MIT", "https://mit"));
  }

  @Test
  void metadataVersionsAreSortedNewestFirst() {
    FakeWeb web =
        new FakeWeb()
            .get(
                metadataUrl("org.example", "lib"),
                FakeWeb.metadata("1.10", "1.9", "1.10-RC1", "1.9"));
    MavenRepository repository =
        new MavenRepository(REPO, web, InMemoryPomFetcher.fromXml(List.of()));
    assertThat(repository.versions(MavenCoordinate.of("org.example", "lib")))
        .containsExactly("1.10", "1.10-RC1", "1.9");
    assertThat(web.requests).hasSize(1);
    repository.versions(MavenCoordinate.of("org.example", "lib"));
    assertThat(web.requests).as("memoized").hasSize(1);
  }
}
