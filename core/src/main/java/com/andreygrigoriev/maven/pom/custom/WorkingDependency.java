package com.andreygrigoriev.maven.pom.custom;

import com.andreygrigoriev.maven.model.MavenCoordinate;
import com.andreygrigoriev.maven.pom.ManagedDependency;
import com.andreygrigoriev.maven.pom.ManagementKey;
import com.andreygrigoriev.maven.pom.raw.RawDependency;
import java.util.function.UnaryOperator;

/**
 * A dependency or management entry during one model build, tagged with the POM that declares it.
 * Instances are never shared between builds.
 *
 * @author Andrey Grigoriev
 * @since 3.4.0
 */
final class WorkingDependency {
  private final String groupId;
  private final String artifactId;
  private String version;
  private final String type;
  private final String classifier;
  private final String scope;
  private final MavenCoordinate source;

  private WorkingDependency(
      String groupId,
      String artifactId,
      String version,
      String type,
      String classifier,
      String scope,
      MavenCoordinate source) {
    this.groupId = groupId;
    this.artifactId = artifactId;
    this.version = version;
    this.type = type;
    this.classifier = classifier;
    this.scope = scope;
    this.source = source;
  }

  static WorkingDependency of(RawDependency raw, MavenCoordinate source) {
    return new WorkingDependency(
        raw.groupId(),
        raw.artifactId(),
        raw.version(),
        raw.type(),
        raw.classifier(),
        raw.scope(),
        source);
  }

  /** Wraps an entry imported from a BOM's effective management, keeping its source. */
  static WorkingDependency managed(ManagedDependency entry) {
    ManagementKey key = entry.key();
    return new WorkingDependency(
        key.groupId(),
        key.artifactId(),
        entry.version(),
        key.type(),
        key.classifier().isEmpty() ? null : key.classifier(),
        null,
        entry.source());
  }

  /** Returns a copy with every string field passed through {@code interpolate}. */
  WorkingDependency interpolated(UnaryOperator<String> interpolate) {
    return new WorkingDependency(
        interpolate.apply(groupId),
        interpolate.apply(artifactId),
        interpolate.apply(version),
        interpolate.apply(type),
        interpolate.apply(classifier),
        interpolate.apply(scope),
        source);
  }

  /** Maven's management key: groupId, artifactId, type (default jar) and classifier. */
  ManagementKey key() {
    return ManagementKey.of(groupId, artifactId, type, classifier);
  }

  boolean isBomImport() {
    String effectiveType = type == null || type.isBlank() ? RawDependency.DEFAULT_TYPE : type;
    return "pom".equals(effectiveType) && "import".equals(scope);
  }

  ManagedDependency toManaged() {
    return new ManagedDependency(key(), version, source);
  }

  String groupId() {
    return groupId;
  }

  String artifactId() {
    return artifactId;
  }

  String version() {
    return version;
  }

  void injectVersion(String managedVersion) {
    this.version = managedVersion;
  }
}
