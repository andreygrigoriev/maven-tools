package com.andreygrigoriev.maven.cli;

import static com.andreygrigoriev.maven.cli.InsightsTest.REPO;
import static com.andreygrigoriev.maven.cli.InsightsTest.daysAgo;
import static com.andreygrigoriev.maven.cli.InsightsTest.metadataUrl;
import static com.andreygrigoriev.maven.cli.InsightsTest.pomUrl;
import static org.assertj.core.api.Assertions.assertThat;

import com.andreygrigoriev.maven.pom.EffectivePomResult;
import com.andreygrigoriev.maven.pom.InMemoryPomFetcher;
import com.andreygrigoriev.maven.pom.PomFetcher;
import com.andreygrigoriev.maven.pom.PomResolver;
import com.andreygrigoriev.maven.pom.custom.CustomModelEngine;
import java.util.List;
import org.junit.jupiter.api.Test;

class UpgradesTest {

  private static final String PARENT =
      """
      <project><modelVersion>4.0.0</modelVersion>
        <groupId>org.example</groupId><artifactId>parent</artifactId><version>1.0</version>
        <packaging>pom</packaging>
        <dependencyManagement><dependencies>
          <dependency><groupId>org.example</groupId><artifactId>managed</artifactId>
            <version>1.0</version></dependency>
        </dependencies></dependencyManagement>
      </project>
      """;

  private static final String APP =
      """
      <project><modelVersion>4.0.0</modelVersion>
        <parent><groupId>org.example</groupId><artifactId>parent</artifactId><version>1.0</version></parent>
        <artifactId>app</artifactId>
        <properties><plugin.version>3.0.0</plugin.version></properties>
        <dependencies>
          <dependency><groupId>org.example</groupId><artifactId>lib</artifactId><version>1.0</version></dependency>
          <dependency><groupId>org.example</groupId><artifactId>managed</artifactId></dependency>
        </dependencies>
        <build><plugins><plugin><groupId>org.example</groupId><artifactId>tool</artifactId>
          <version>${plugin.version}</version></plugin></plugins></build>
      </project>
      """;

  private static FakeWeb web() {
    return new FakeWeb()
        .get(metadataUrl("org.example", "parent"), FakeWeb.metadata("1.0", "1.1"))
        .get(metadataUrl("org.example", "lib"), FakeWeb.metadata("1.0", "1.1", "1.2", "2.0"))
        .get(metadataUrl("org.example", "managed"), FakeWeb.metadata("1.0", "1.5"))
        .get(metadataUrl("org.example", "tool"), FakeWeb.metadata("3.0.0", "3.0.1"));
  }

  private static Tree recommend(FakeWeb web, Upgrades.Mode mode, Integer cooldown) {
    PomFetcher fetcher = InMemoryPomFetcher.fromXml(List.of(PARENT));
    EffectivePomResult resolved =
        new PomResolver(new CustomModelEngine(), fetcher).resolve(APP, List.of());
    MavenRepository repository = new MavenRepository(REPO, web, fetcher);
    Security security = new Security(web, repository);
    return new Upgrades(repository, security, new Insights(repository, security))
        .recommend(resolved, mode, false, cooldown);
  }

  @SuppressWarnings("unchecked")
  private static List<Tree> list(Tree tree, String key) {
    return (List<Tree>) tree.get(key);
  }

  @Test
  void minorAndPatchUpdatesBecomeEditsAndMajorsNeedAttention() {
    Tree result = recommend(web(), Upgrades.Mode.MINOR_PATCH, null);
    assertThat(list(result, "deterministicActions"))
        .extracting(a -> a.get("kind") + " " + a.get("artifactId") + " " + a.get("target"))
        .containsExactlyInAnyOrder(
            "bom_bump parent 1.1", "plugin_bump tool 3.0.1", "explicit_bump lib 1.2");
    Tree plugin =
        list(result, "deterministicActions").stream()
            .filter(a -> "plugin_bump".equals(a.get("kind")))
            .findFirst()
            .orElseThrow();
    assertThat(plugin)
        .containsEntry("editTarget", "property")
        .containsEntry("propertyName", "plugin.version");
    assertThat(list(result, "needsAttention"))
        .extracting(a -> a.get("kind") + " " + a.get("artifactId"))
        .containsExactly("major_available lib");
  }

  @Test
  void allModeMakesTheMajorAnEdit() {
    Tree result = recommend(web(), Upgrades.Mode.ALL, null);
    assertThat(list(result, "deterministicActions"))
        .anySatisfy(
            a -> assertThat(a).containsEntry("artifactId", "lib").containsEntry("target", "2.0"));
    assertThat(list(result, "needsAttention")).isEmpty();
  }

  @Test
  void aReleaseCooldownHoldsBackToAnOlderVersion() {
    FakeWeb web =
        web()
            .published(pomUrl("org.example", "lib", "1.2"), daysAgo(2))
            .published(pomUrl("org.example", "lib", "1.1"), daysAgo(30));
    Tree result = recommend(web, Upgrades.Mode.MINOR_PATCH, 7);
    assertThat(list(result, "deterministicActions"))
        .anySatisfy(
            a ->
                assertThat(a)
                    .containsEntry("artifactId", "lib")
                    .containsEntry("target", "1.1")
                    .containsEntry("heldBackFrom", "1.2"));
    assertThat(result.get("warnings").toString()).contains("Release cooldown");
  }
}
