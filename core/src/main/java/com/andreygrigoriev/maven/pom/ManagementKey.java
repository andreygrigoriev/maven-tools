package com.andreygrigoriev.maven.pom;

/**
 * Composite key for {@code <dependencyManagement>} entries. Per Maven semantics, the same {@code
 * groupId:artifactId} can be managed at different versions for different {@code <type>}/{@code
 * <classifier>} combinations (e.g., {@code jar} vs {@code test-jar}). The string {@code
 * "groupId:artifactId"} alone is too coarse.
 *
 * @param groupId interpolated groupId
 * @param artifactId interpolated artifactId
 * @param type interpolated type, {@code jar} when not declared
 * @param classifier interpolated classifier, empty when not declared
 * @author Andrey Grigoriev
 * @since 3.4.0
 */
public record ManagementKey(String groupId, String artifactId, String type, String classifier) {

  /**
   * Builds a key, normalising the default type and classifier.
   *
   * @param groupId groupId
   * @param artifactId artifactId
   * @param type type, null or blank for {@code jar}
   * @param classifier classifier, null for none
   * @return the normalised key
   */
  public static ManagementKey of(
      String groupId, String artifactId, String type, String classifier) {
    return new ManagementKey(
        groupId,
        artifactId,
        type == null || type.isBlank() ? "jar" : type,
        classifier == null ? "" : classifier);
  }

  /**
   * Returns the short {@code groupId:artifactId} form used in warnings.
   *
   * @return the display form
   */
  public String display() {
    return groupId + ":" + artifactId;
  }
}
