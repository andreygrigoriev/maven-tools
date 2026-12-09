package com.andreygrigoriev.maven.pom.raw;

import com.andreygrigoriev.maven.model.MavenCoordinate;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * An immutable POM as written: only the elements the resolver uses, before inheritance,
 * interpolation or profile injection. Produced by {@link RawPomParser}.
 *
 * @param modelVersion declared {@code <modelVersion>}
 * @param groupId declared groupId, null when inherited from {@code <parent>}
 * @param artifactId declared artifactId
 * @param version declared version, null when inherited from {@code <parent>}
 * @param packaging declared packaging, null when absent
 * @param name declared name
 * @param description declared description
 * @param url declared url
 * @param parent the {@code <parent>} element, or null
 * @param properties {@code <properties>} in document order
 * @param dependencies {@code <dependencies>}
 * @param dependencyManagement {@code <dependencyManagement><dependencies>}
 * @param plugins {@code <build><plugins>}
 * @param pluginManagement {@code <build><pluginManagement><plugins>}
 * @param profiles {@code <profiles>}
 * @author Andrey Grigoriev
 * @since 3.4.0
 */
public record RawModel(
    String modelVersion,
    String groupId,
    String artifactId,
    String version,
    String packaging,
    String name,
    String description,
    String url,
    RawParent parent,
    Map<String, String> properties,
    List<RawDependency> dependencies,
    List<RawDependency> dependencyManagement,
    List<RawPlugin> plugins,
    List<RawPlugin> pluginManagement,
    List<RawProfile> profiles) {

  public RawModel {
    properties = orderedCopy(properties);
    dependencies = List.copyOf(dependencies);
    dependencyManagement = List.copyOf(dependencyManagement);
    plugins = List.copyOf(plugins);
    pluginManagement = List.copyOf(pluginManagement);
    profiles = List.copyOf(profiles);
  }

  /**
   * Returns the coordinate this POM identifies itself with: its own groupId and version, or those
   * of its {@code <parent>} when omitted. Values are not interpolated.
   *
   * @return the model's coordinate; parts may be null for incomplete POMs
   */
  public MavenCoordinate coordinate() {
    String effectiveGroupId = groupId;
    String effectiveVersion = version;
    if (parent != null) {
      if (effectiveGroupId == null) effectiveGroupId = parent.groupId();
      if (effectiveVersion == null) effectiveVersion = parent.version();
    }
    return MavenCoordinate.of(effectiveGroupId, artifactId, effectiveVersion);
  }

  /**
   * Returns {@code groupId:artifactId:version} of {@link #coordinate()}, or null when a part is
   * missing.
   *
   * @return the model id used as the key in bundles and caches
   */
  public String id() {
    MavenCoordinate coordinate = coordinate();
    if (coordinate.groupId() == null
        || coordinate.artifactId() == null
        || coordinate.version() == null) {
      return null;
    }
    return coordinate.toCoordinateString();
  }

  /**
   * Builds an empty stand-in model for a parent or BOM that could not be fetched, as Maven would
   * see an empty {@code pom}-packaged project.
   *
   * @param coordinate the coordinate that was requested
   * @return a model with only coordinates and {@code pom} packaging
   */
  public static RawModel placeholder(MavenCoordinate coordinate) {
    return new RawModel(
        "4.0.0",
        coordinate.groupId(),
        coordinate.artifactId(),
        coordinate.version(),
        "pom",
        null,
        null,
        null,
        null,
        Map.of(),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        List.of());
  }

  static Map<String, String> orderedCopy(Map<String, String> source) {
    return Collections.unmodifiableMap(new LinkedHashMap<>(source));
  }
}
