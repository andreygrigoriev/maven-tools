package com.andreygrigoriev.maven.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.andreygrigoriev.maven.pom.InMemoryPomFetcher;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MavenToolsCliTest {

  private static final String BOM =
      """
      <project><modelVersion>4.0.0</modelVersion><groupId>org.example</groupId>
        <artifactId>example-bom</artifactId><version>1.0</version><packaging>pom</packaging>
        <properties><lib.version>2.5</lib.version></properties>
        <dependencyManagement><dependencies>
          <dependency><groupId>org.example</groupId><artifactId>lib</artifactId>
            <version>${lib.version}</version></dependency>
        </dependencies></dependencyManagement></project>
      """;

  private static final String APP =
      """
      <project><modelVersion>4.0.0</modelVersion><groupId>org.example</groupId>
        <artifactId>app</artifactId><version>1.0</version>
        <dependencyManagement><dependencies>
          <dependency><groupId>org.example</groupId><artifactId>example-bom</artifactId>
            <version>1.0</version><type>pom</type><scope>import</scope></dependency>
        </dependencies></dependencyManagement>
        <dependencies>
          <dependency><groupId>org.example</groupId><artifactId>lib</artifactId></dependency>
          <dependency><groupId>org.example</groupId><artifactId>other</artifactId>
            <version>"quoted"</version></dependency>
        </dependencies></project>
      """;

  @TempDir Path directory;

  private final ByteArrayOutputStream out = new ByteArrayOutputStream();
  private final ByteArrayOutputStream err = new ByteArrayOutputStream();

  private int run(String... args) {
    MavenToolsCli cli =
        new MavenToolsCli(
            new PrintStream(out, true, StandardCharsets.UTF_8),
            new PrintStream(err, true, StandardCharsets.UTF_8),
            Map.of(),
            _ -> InMemoryPomFetcher.fromXml(List.of(BOM)));
    return cli.run(args);
  }

  private Path write(String name, String content) throws IOException {
    return Files.writeString(directory.resolve(name), content);
  }

  private String out() {
    return out.toString(StandardCharsets.UTF_8);
  }

  private String err() {
    return err.toString(StandardCharsets.UTF_8);
  }

  @Test
  void resolvesManagedVersionsAsText() throws IOException {
    Path pom = write("pom.xml", APP);
    assertThat(run("resolve", pom.toString())).isEqualTo(MavenToolsCli.OK);
    assertThat(out())
        .contains("imported BOMs: org.example:example-bom:1.0")
        .containsPattern(
            "org\\.example:lib\\s+2\\.5 {2}\\(managed by org.example:example-bom:1.0\\)")
        .contains("(declared)");
  }

  @Test
  void resolvesAsEscapedJson() throws IOException {
    Path pom = write("pom.xml", APP);
    assertThat(run("resolve", "--json", pom.toString())).isEqualTo(MavenToolsCli.OK);
    assertThat(out())
        .startsWith("{\"pom\":")
        .contains(
            "{\"groupId\":\"org.example\",\"artifactId\":\"lib\",\"effectiveVersion\":\"2.5\","
                + "\"source\":\"MANAGED\",\"managedBy\":{\"groupId\":\"org.example\","
                + "\"artifactId\":\"example-bom\",\"version\":\"1.0\"},\"conflicts\":[],"
                + "\"directlyEditable\":false}")
        .contains("\"effectiveVersion\":\"\\\"quoted\\\"\"")
        .contains("\"warnings\":[]");
  }

  @Test
  void sideloadedPomsAreAvailableToTheResolution() throws IOException {
    Path parent =
        write(
            "parent.xml",
            """
            <project><modelVersion>4.0.0</modelVersion><groupId>org.example</groupId>
              <artifactId>unreleased-parent</artifactId><version>9-SNAPSHOT</version>
              <packaging>pom</packaging><dependencyManagement><dependencies>
                <dependency><groupId>org.example</groupId><artifactId>lib</artifactId>
                  <version>7</version></dependency>
              </dependencies></dependencyManagement></project>
            """);
    Path child =
        write(
            "child.xml",
            """
            <project><modelVersion>4.0.0</modelVersion><parent><groupId>org.example</groupId>
              <artifactId>unreleased-parent</artifactId><version>9-SNAPSHOT</version></parent>
              <artifactId>child</artifactId><dependencies><dependency>
              <groupId>org.example</groupId><artifactId>lib</artifactId></dependency>
              </dependencies></project>
            """);
    assertThat(run("resolve", "--sideload", parent.toString(), child.toString()))
        .isEqualTo(MavenToolsCli.OK);
    assertThat(out()).containsPattern("org\\.example:lib\\s+7");
  }

  @Test
  void resolveAllReportsEachPomAndKeepsGoingAfterAFailure() throws IOException {
    Path good = write("good.xml", APP);
    Path bad = write("bad.xml", "<not-a-pom/>");
    assertThat(run("resolve-all", "--json", bad.toString(), good.toString()))
        .isEqualTo(MavenToolsCli.FAILED);
    assertThat(out())
        // JSON escapes the backslashes of a Windows path
        .startsWith(
            "[{\"pom\":\""
                + bad.toString().replace("\\", "\\\\")
                + "\",\"error\":\"Input is not a valid POM")
        .contains("\"effectiveVersion\":\"2.5\"");
  }

  @Test
  void anInvalidPomFailsWithStatusOne() throws IOException {
    Path pom = write("pom.xml", "<project><artifactId>");
    assertThat(run("resolve", pom.toString())).isEqualTo(MavenToolsCli.FAILED);
    assertThat(err()).contains("Input is not a valid POM");
  }

  @Test
  void usageErrorsExitWithStatusTwo() {
    assertThat(run()).isEqualTo(MavenToolsCli.USAGE);
    assertThat(run("frobnicate")).isEqualTo(MavenToolsCli.USAGE);
    assertThat(run("resolve", "--bogus", "pom.xml")).isEqualTo(MavenToolsCli.USAGE);
    assertThat(run("resolve", "--timeout", "soon", "pom.xml")).isEqualTo(MavenToolsCli.USAGE);
    assertThat(run("resolve", "a.xml", "b.xml")).isEqualTo(MavenToolsCli.USAGE);
    assertThat(run("resolve", directory.resolve("missing.xml").toString()))
        .isEqualTo(MavenToolsCli.USAGE);
    assertThat(err()).contains("unknown command: frobnicate").contains("maven-tools --help");
  }

  @Test
  void helpPrintsUsage() {
    assertThat(run("--help")).isEqualTo(MavenToolsCli.OK);
    assertThat(out()).contains("Usage: maven-tools COMMAND");
  }

  @Test
  void versionPrintsTheBuildVersion() {
    assertThat(run("--version")).isEqualTo(MavenToolsCli.OK);
    assertThat(out().strip()).matches("maven-tools \\d+\\.\\d+\\.\\d+.*");
  }

  private int runWithWeb(FakeWeb web, String... args) {
    return new MavenToolsCli(
            new PrintStream(out, true, StandardCharsets.UTF_8),
            new PrintStream(err, true, StandardCharsets.UTF_8),
            Map.of("MAVEN_TOOLS_REPOSITORY", InsightsTest.REPO),
            _ -> InMemoryPomFetcher.fromXml(List.of(BOM)),
            _ -> web)
        .run(args);
  }

  @Test
  void latestPrintsJson() {
    FakeWeb web =
        new FakeWeb()
            .get(
                InsightsTest.metadataUrl("org.example", "lib"), FakeWeb.metadata("1.0", "2.0-RC1"));
    assertThat(runWithWeb(web, "latest", "org.example:lib", "--json")).isEqualTo(MavenToolsCli.OK);
    assertThat(out())
        .startsWith("{\"dependency\":\"org.example:lib\",\"status\":\"success\",\"latest\":\"1.0\"")
        .contains("\"latestRc\":\"2.0-RC1\"");
  }

  @Test
  void anUnknownDependencyExitsWithStatusOne() {
    assertThat(runWithWeb(new FakeWeb(), "latest", "org.example:none", "org.example:other"))
        .isEqualTo(MavenToolsCli.FAILED);
    assertThat(out()).contains("status: not_found");
  }

  @Test
  void compareTakesTheDependenciesOfAPom() throws IOException {
    Path pom = write("pom.xml", APP);
    FakeWeb web =
        new FakeWeb()
            .get(InsightsTest.metadataUrl("org.example", "lib"), FakeWeb.metadata("1.0", "1.1"))
            .get(InsightsTest.metadataUrl("org.example", "other"), FakeWeb.metadata("1.0"));
    runWithWeb(web, "compare", "--pom", pom.toString(), "--no-security", "--json");
    assertThat(out()).contains("\"dependency\":\"org.example:lib\"").contains("\"updateSummary\"");
  }

  @Test
  void optionsThatDoNotApplyAreUsageErrors() {
    assertThat(run("latest", "org.example:lib", "--offline")).isEqualTo(MavenToolsCli.USAGE);
    assertThat(err()).contains("--offline does not apply to latest");
    assertThat(run("compare", "a:b:1", "--pom", "pom.xml")).isEqualTo(MavenToolsCli.USAGE);
    assertThat(run("latest")).isEqualTo(MavenToolsCli.USAGE);
    assertThat(runWithWeb(new FakeWeb(), "latest", "a:b", "--stability", "nightly"))
        .isEqualTo(MavenToolsCli.USAGE);
    assertThat(runWithWeb(new FakeWeb(), "docs", "fetch", "x")).isEqualTo(MavenToolsCli.USAGE);
  }
}
