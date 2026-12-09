package com.andreygrigoriev.maven.pom.custom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.andreygrigoriev.maven.pom.EffectiveModel;
import com.andreygrigoriev.maven.pom.InMemoryPomFetcher;
import com.andreygrigoriev.maven.pom.ManagementKey;
import com.andreygrigoriev.maven.pom.PomFetcher;
import com.andreygrigoriev.maven.pom.PomInputLimits;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * Behaviour of the custom engine on its own. Parity with Maven is pinned by the differential tests
 * in the pom-maven module; these tests cover the engine's contracts and budgets.
 */
class CustomModelEngineTest {

  private final CustomModelEngine engine = new CustomModelEngine();
  private final List<String> warnings = new ArrayList<>();

  private EffectiveModel build(String root, String... repository) {
    return engine.build(root, InMemoryPomFetcher.fromXml(List.of(repository)), warnings);
  }

  private static ManagementKey jar(String artifactId) {
    return ManagementKey.of("g", artifactId, null, null);
  }

  @Test
  void parentExpressionsBindToTheChild() {
    EffectiveModel model =
        build(
            """
            <project><parent><groupId>g</groupId><artifactId>parent</artifactId>
              <version>1</version></parent><artifactId>app</artifactId><version>2</version>
              <dependencies><dependency><groupId>g</groupId><artifactId>a</artifactId>
              </dependency></dependencies></project>
            """,
            """
            <project><groupId>g</groupId><artifactId>parent</artifactId><version>1</version>
              <packaging>pom</packaging><properties><own>${project.version}</own></properties>
              <dependencyManagement><dependencies><dependency><groupId>g</groupId>
              <artifactId>a</artifactId><version>${own}</version></dependency>
              </dependencies></dependencyManagement></project>
            """);
    assertThat(model.properties()).containsEntry("own", "2");
    assertThat(model.dependencyVersions()).containsEntry(jar("a"), "2");
    assertThat(model.ancestors()).hasSize(1);
  }

  @Test
  void directManagementWinsOverImportsAndTheFirstImportWins() {
    EffectiveModel model =
        build(
            """
            <project><modelVersion>4.0.0</modelVersion><groupId>g</groupId><artifactId>app</artifactId><version>1</version>
              <dependencyManagement><dependencies>
                <dependency><groupId>g</groupId><artifactId>bom1</artifactId><version>1</version>
                  <type>pom</type><scope>import</scope></dependency>
                <dependency><groupId>g</groupId><artifactId>bom2</artifactId><version>1</version>
                  <type>pom</type><scope>import</scope></dependency>
                <dependency><groupId>g</groupId><artifactId>a</artifactId><version>9</version>
                </dependency>
              </dependencies></dependencyManagement></project>
            """,
            bom("bom1", "<v>1</v>", "a", "${v}", "b", "${v}"),
            bom("bom2", "<v>2</v>", "b", "${v}", "c", "${v}"));
    assertThat(model.dependencyManagement())
        .extracting(m -> m.key().artifactId() + "=" + m.version())
        .containsExactly("a=9", "b=1", "c=2");
    assertThat(warnings).isEmpty();
  }

  @Test
  void aCyclicImportContributesNothingAndWarns() {
    EffectiveModel model =
        build(
            """
            <project><groupId>g</groupId><artifactId>app</artifactId><version>1</version>
              <dependencyManagement><dependencies>
                <dependency><groupId>g</groupId><artifactId>x</artifactId><version>1</version>
                  <type>pom</type><scope>import</scope></dependency>
              </dependencies></dependencyManagement></project>
            """,
            importing("x", "y", "from-x"),
            importing("y", "x", "from-y"));
    assertThat(model.dependencyManagement()).isEmpty();
    assertThat(warnings).anyMatch(w -> w.contains("form a cycle"));
  }

  @Test
  void anUnfetchableParentBecomesAWarning() {
    EffectiveModel model =
        build(
            """
            <project><parent><groupId>g</groupId><artifactId>gone</artifactId>
              <version>1</version></parent><artifactId>app</artifactId></project>
            """);
    assertThat(model.project().version()).isEqualTo("1");
    assertThat(warnings).contains("Parent or imported BOM g:gone:1 could not be fetched");
  }

  @Test
  void aParentCycleStopsTheWalkWithAWarning() {
    build(
        """
        <project><parent><groupId>g</groupId><artifactId>a</artifactId><version>1</version>
          </parent><artifactId>app</artifactId></project>
        """,
        "<project><parent><groupId>g</groupId><artifactId>b</artifactId><version>1</version>"
            + "</parent><artifactId>a</artifactId></project>",
        "<project><parent><groupId>g</groupId><artifactId>a</artifactId><version>1</version>"
            + "</parent><artifactId>b</artifactId></project>");
    assertThat(warnings).anyMatch(w -> w.startsWith("The parents form a cycle"));
  }

  @Test
  void theModelCountIsBounded() {
    StringBuilder imports = new StringBuilder();
    for (int i = 0; i <= PomInputLimits.MAX_MODELS; i++) {
      imports.append(
          "<dependency><groupId>g</groupId><artifactId>b"
              + i
              + "</artifactId><version>1</version><type>pom</type><scope>import</scope>"
              + "</dependency>");
    }
    String root =
        "<project><groupId>g</groupId><artifactId>app</artifactId><version>1</version>"
            + "<dependencyManagement><dependencies>"
            + imports
            + "</dependencies></dependencyManagement></project>";
    // Generated on demand: an in-memory bundle of this size would hit the bundle limit first.
    PomFetcher fetcher = coordinate -> Optional.of(bom(coordinate.artifactId(), "", "a", "1"));
    assertThatThrownBy(() -> engine.build(root, fetcher, warnings))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("fetched models");
  }

  @Test
  void aBomWithAModelErrorContributesNothing() {
    EffectiveModel model =
        build(
            """
            <project><groupId>g</groupId><artifactId>app</artifactId><version>1</version>
              <dependencyManagement><dependencies>
                <dependency><groupId>g</groupId><artifactId>bad</artifactId><version>1</version>
                  <type>pom</type><scope>import</scope></dependency>
              </dependencies></dependencyManagement></project>
            """,
            // No <modelVersion>: Maven's validator fails the BOM's build.
            "<project><groupId>g</groupId><artifactId>bad</artifactId><version>1</version>"
                + "<packaging>pom</packaging><dependencyManagement><dependencies><dependency>"
                + "<groupId>g</groupId><artifactId>a</artifactId><version>1</version></dependency>"
                + "</dependencies></dependencyManagement></project>");
    assertThat(model.dependencyManagement()).isEmpty();
    assertThat(warnings).anyMatch(w -> w.contains("'modelVersion' is missing"));
  }

  @Test
  void unsafeImportCoordinatesAreRejected() {
    String root =
        """
        <project><groupId>g</groupId><artifactId>app</artifactId><version>1</version>
          <dependencyManagement><dependencies>
            <dependency><groupId>../../etc</groupId><artifactId>x</artifactId>
              <version>1</version><type>pom</type><scope>import</scope></dependency>
          </dependencies></dependencyManagement></project>
        """;
    assertThatThrownBy(() -> build(root)).isInstanceOf(IllegalArgumentException.class);
  }

  private static String bom(String artifactId, String properties, String... entries) {
    StringBuilder management = new StringBuilder();
    for (int i = 0; i < entries.length; i += 2) {
      management
          .append("<dependency><groupId>g</groupId><artifactId>")
          .append(entries[i])
          .append("</artifactId><version>")
          .append(entries[i + 1])
          .append("</version></dependency>");
    }
    return "<project><modelVersion>4.0.0</modelVersion><groupId>g</groupId><artifactId>"
        + artifactId
        + "</artifactId><version>1</version><packaging>pom</packaging><properties>"
        + properties
        + "</properties><dependencyManagement><dependencies>"
        + management
        + "</dependencies></dependencyManagement></project>";
  }

  private static String importing(String artifactId, String imported, String managed) {
    return "<project><modelVersion>4.0.0</modelVersion><groupId>g</groupId><artifactId>"
        + artifactId
        + "</artifactId><version>1</version><packaging>pom</packaging>"
        + "<dependencyManagement><dependencies>"
        + "<dependency><groupId>g</groupId><artifactId>"
        + imported
        + "</artifactId><version>1</version><type>pom</type><scope>import</scope></dependency>"
        + "<dependency><groupId>g</groupId><artifactId>"
        + managed
        + "</artifactId><version>1</version></dependency>"
        + "</dependencies></dependencyManagement></project>";
  }
}
