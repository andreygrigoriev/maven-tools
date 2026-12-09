package com.andreygrigoriev.maven.pom.custom;

import com.andreygrigoriev.maven.model.MavenCoordinate;
import com.andreygrigoriev.maven.pom.raw.RawModel;
import com.andreygrigoriev.maven.pom.raw.RawParent;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A mutable model during one build: one lineage member after normalization and profile injection,
 * and, for the model being built, the result of inheritance assembly.
 *
 * @author Andrey Grigoriev
 * @since 3.4.0
 */
final class WorkingModel {
  final RawModel raw;
  String groupId;
  final String artifactId;
  String version;
  final String packaging;
  final String name;
  String description;
  String url;
  final RawParent parent;
  RawParent interpolatedParent;
  Map<String, String> properties;
  List<WorkingDependency> dependencies;
  List<WorkingDependency> management;
  final List<String> activeProfiles = new ArrayList<>();

  WorkingModel(RawModel raw) {
    this.raw = raw;
    this.groupId = raw.groupId();
    this.artifactId = raw.artifactId();
    this.version = raw.version();
    this.packaging = raw.packaging();
    this.name = raw.name();
    this.description = raw.description();
    this.url = raw.url();
    this.parent = raw.parent();
    this.properties = new LinkedHashMap<>(raw.properties());
    MavenCoordinate source = raw.coordinate();
    this.dependencies =
        new ArrayList<>(
            raw.dependencies().stream().map(d -> WorkingDependency.of(d, source)).toList());
    this.management =
        new ArrayList<>(
            raw.dependencyManagement().stream().map(d -> WorkingDependency.of(d, source)).toList());
  }

  /**
   * Resolves a model field the way Maven's reflection-based value source does for {@code
   * ${project.<path>}}, {@code ${pom.<path>}} and unprefixed {@code ${<path>}} expressions. Values
   * are returned uninterpolated; the interpolator expands them recursively.
   *
   * @param path the field path, e.g. {@code version} or {@code parent.version}
   * @return the raw field value, or null when unknown or unset
   */
  String field(String path) {
    return switch (path) {
      case "groupId" -> groupId;
      case "artifactId" -> artifactId;
      case "version" -> version;
      case "packaging" -> packaging == null ? "jar" : packaging;
      case "name" -> name;
      case "description" -> description;
      case "url" -> url;
      case "modelVersion" -> "4.0.0";
      case "id" ->
          groupId == null || artifactId == null || version == null
              ? null
              : groupId + ":" + artifactId + ":" + field("packaging") + ":" + version;
      case "parent.groupId" -> parent == null ? null : parent.groupId();
      case "parent.artifactId" -> parent == null ? null : parent.artifactId();
      case "parent.version" -> parent == null ? null : parent.version();
      // The super POM's <build> defaults. The project has no base directory here, so, as with the
      // Maven engine, ${project.basedir} stays unresolved. A POM's own <build> overrides are not
      // read.
      case "build.directory" -> "${project.basedir}/target";
      case "build.outputDirectory" -> "${project.build.directory}/classes";
      case "build.testOutputDirectory" -> "${project.build.directory}/test-classes";
      case "build.finalName" -> "${project.artifactId}-${project.version}";
      case "build.sourceDirectory" -> "${project.basedir}/src/main/java";
      case "build.scriptSourceDirectory" -> "${project.basedir}/src/main/scripts";
      case "build.testSourceDirectory" -> "${project.basedir}/src/test/java";
      case "reporting.outputDirectory" -> "${project.build.directory}/site";
      default -> null;
    };
  }
}
