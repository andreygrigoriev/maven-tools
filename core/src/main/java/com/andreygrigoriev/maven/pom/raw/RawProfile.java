package com.andreygrigoriev.maven.pom.raw;

import java.util.List;
import java.util.Map;

/**
 * A {@code <profile>} element, limited to the parts the resolver evaluates.
 *
 * @param id profile id ({@code default} when absent, as in Maven)
 * @param activeByDefault whether {@code <activation><activeByDefault>} is {@code true}
 * @param environmentActivation whether the activation has a {@code jdk}, {@code os}, {@code
 *     property} or {@code file} activator. These are never evaluated: they would read the host.
 * @param properties profile {@code <properties>}
 * @param dependencies profile {@code <dependencies>}
 * @param dependencyManagement profile {@code <dependencyManagement>} entries
 * @author Andrey Grigoriev
 * @since 3.4.0
 */
public record RawProfile(
    String id,
    boolean activeByDefault,
    boolean environmentActivation,
    Map<String, String> properties,
    List<RawDependency> dependencies,
    List<RawDependency> dependencyManagement) {

  public RawProfile {
    properties = RawModel.orderedCopy(properties);
    dependencies = List.copyOf(dependencies);
    dependencyManagement = List.copyOf(dependencyManagement);
  }
}
