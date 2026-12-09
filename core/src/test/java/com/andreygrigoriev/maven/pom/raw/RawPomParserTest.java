package com.andreygrigoriev.maven.pom.raw;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.andreygrigoriev.maven.pom.PomInputLimits;
import org.junit.jupiter.api.Test;

class RawPomParserTest {

  @Test
  void readsCoordinatesPropertiesDependenciesAndProfiles() {
    RawModel model =
        RawPomParser.parse(
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <project xmlns="http://maven.apache.org/POM/4.0.0">
              <modelVersion>4.0.0</modelVersion>
              <parent><groupId>p</groupId><artifactId>parent</artifactId><version>1</version>
                <relativePath>../ignored</relativePath></parent>
              <artifactId>app</artifactId>
              <!-- comments are ignored -->
              <properties><b>2</b><a> <![CDATA[1]]> </a><amp>x&amp;y</amp></properties>
              <dependencyManagement><dependencies>
                <dependency><groupId>g</groupId><artifactId>bom</artifactId><version>1</version>
                  <type>pom</type><scope>import</scope></dependency>
              </dependencies></dependencyManagement>
              <dependencies>
                <dependency><groupId>g</groupId><artifactId>lib</artifactId>
                  <classifier>tests</classifier></dependency>
              </dependencies>
              <profiles>
                <profile><id>on</id><activation><activeByDefault>true</activeByDefault></activation>
                  <properties><c>3</c></properties></profile>
                <profile><id>jdk</id><activation><jdk>21</jdk></activation></profile>
              </profiles>
            </project>
            """);

    assertThat(model.modelVersion()).isEqualTo("4.0.0");
    assertThat(model.groupId()).isNull();
    assertThat(model.id()).isEqualTo("p:app:1");
    assertThat(model.properties())
        .containsExactly(
            java.util.Map.entry("b", "2"),
            java.util.Map.entry("a", "1"),
            java.util.Map.entry("amp", "x&y"));
    assertThat(model.dependencyManagement())
        .singleElement()
        .satisfies(
            d -> {
              assertThat(d.isBomImport()).isTrue();
              assertThat(d.typeOrDefault()).isEqualTo("pom");
            });
    assertThat(model.dependencies())
        .singleElement()
        .satisfies(
            d -> {
              assertThat(d.typeOrDefault()).isEqualTo("jar");
              assertThat(d.classifier()).isEqualTo("tests");
              assertThat(d.version()).isNull();
            });
    assertThat(model.profiles()).hasSize(2);
    assertThat(model.profiles().get(0).activeByDefault()).isTrue();
    assertThat(model.profiles().get(0).properties()).containsEntry("c", "3");
    assertThat(model.profiles().get(1).environmentActivation()).isTrue();
  }

  @Test
  void rejectsNonPomRoots() {
    assertThatThrownBy(() -> RawPomParser.parse("<settings/>"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageStartingWith("Input is not a valid POM");
  }

  @Test
  void rejectsMalformedXml() {
    assertThatThrownBy(() -> RawPomParser.parse("<project><artifactId>a</project>"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageStartingWith("Input is not a valid POM");
  }

  @Test
  void rejectsDoctypesAndExternalEntities() {
    String xxe =
        """
        <?xml version="1.0"?>
        <!DOCTYPE project [<!ENTITY x SYSTEM "file:///etc/passwd">]>
        <project><artifactId>&x;</artifactId></project>
        """;
    assertThatThrownBy(() -> RawPomParser.parse(xxe)).isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void rejectsOversizedDocuments() {
    String huge =
        "<project><description>"
            + "x".repeat(PomInputLimits.MAX_DOCUMENT_CHARS)
            + "</description></project>";
    assertThatThrownBy(() -> RawPomParser.parse(huge)).isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void rejectsExcessiveNesting() {
    String deep =
        "<project>"
            + "<a>".repeat(PomInputLimits.MAX_DEPTH + 1)
            + "</a>".repeat(PomInputLimits.MAX_DEPTH + 1)
            + "</project>";
    assertThatThrownBy(() -> RawPomParser.parse(deep)).isInstanceOf(IllegalArgumentException.class);
  }
}
