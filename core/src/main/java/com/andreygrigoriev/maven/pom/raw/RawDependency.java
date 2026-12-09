package com.andreygrigoriev.maven.pom.raw;

/**
 * A {@code <dependency>} element as written in a POM, before inheritance and interpolation.
 *
 * <p>Every field is the trimmed element text, or null when the element is absent. {@code type}
 * stays null when not declared; {@link #typeOrDefault()} applies Maven's {@code jar} default.
 *
 * @param groupId declared groupId
 * @param artifactId declared artifactId
 * @param version declared version
 * @param type declared type, null when absent
 * @param classifier declared classifier, null when absent
 * @param scope declared scope, null when absent
 * @author Andrey Grigoriev
 * @since 3.4.0
 */
public record RawDependency(
    String groupId,
    String artifactId,
    String version,
    String type,
    String classifier,
    String scope) {

  /** Maven's default dependency type. */
  public static final String DEFAULT_TYPE = "jar";

  /**
   * Returns the declared type, or {@code jar} when absent or blank.
   *
   * @return the effective type
   */
  public String typeOrDefault() {
    return type == null || type.isBlank() ? DEFAULT_TYPE : type;
  }

  /**
   * Whether this is a BOM import ({@code <type>pom</type><scope>import</scope>}).
   *
   * @return true for an import-scope POM dependency
   */
  public boolean isBomImport() {
    return "pom".equals(typeOrDefault()) && "import".equals(scope);
  }
}
