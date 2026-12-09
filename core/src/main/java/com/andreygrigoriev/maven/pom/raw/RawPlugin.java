package com.andreygrigoriev.maven.pom.raw;

import java.util.List;

/**
 * A build {@code <plugin>} element with its plugin-level dependencies.
 *
 * @param groupId declared groupId, null when absent ({@code org.apache.maven.plugins} applies)
 * @param artifactId declared artifactId
 * @param version declared version
 * @param dependencies plugin-level {@code <dependencies>}
 * @author Andrey Grigoriev
 * @since 3.4.0
 */
public record RawPlugin(
    String groupId, String artifactId, String version, List<RawDependency> dependencies) {

  /** Maven's default plugin groupId. */
  public static final String DEFAULT_GROUP_ID = "org.apache.maven.plugins";

  public RawPlugin {
    dependencies = List.copyOf(dependencies);
  }

  /**
   * Returns the declared groupId or Maven's default.
   *
   * @return the effective plugin groupId (uninterpolated)
   */
  public String groupIdOrDefault() {
    return groupId == null ? DEFAULT_GROUP_ID : groupId;
  }
}
