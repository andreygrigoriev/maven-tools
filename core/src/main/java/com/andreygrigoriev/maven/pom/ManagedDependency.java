package com.andreygrigoriev.maven.pom;

import com.andreygrigoriev.maven.model.MavenCoordinate;
import java.util.Objects;

/**
 * One interpolated {@code <dependencyManagement>} entry of an effective model, with the POM whose
 * XML declares its {@code <version>} element.
 *
 * @param key the management key
 * @param version interpolated version; may be null or still contain an unresolved placeholder
 * @param source the parent, BOM or root POM that declares the version
 * @author Andrey Grigoriev
 * @since 3.4.0
 */
public record ManagedDependency(ManagementKey key, String version, MavenCoordinate source) {

  public ManagedDependency {
    Objects.requireNonNull(key, "key must not be null");
    Objects.requireNonNull(source, "source must not be null");
  }
}
