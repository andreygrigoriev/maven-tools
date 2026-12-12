package com.andreygrigoriev.maven.version;

/**
 * Release stage of a version, as classified by {@link VersionComparator}.
 *
 * @author Arvind Menon
 * @since 0.2.0
 */
public enum VersionType {
  STABLE("stable"),
  RC("rc"),
  BETA("beta"),
  ALPHA("alpha"),
  MILESTONE("milestone");

  private final String displayName;

  VersionType(String displayName) {
    this.displayName = displayName;
  }

  /** Lower-case name used in output, e.g. {@code rc}. */
  public String getDisplayName() {
    return displayName;
  }
}
