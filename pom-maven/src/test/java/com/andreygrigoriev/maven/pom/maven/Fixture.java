package com.andreygrigoriev.maven.pom.maven;

import com.andreygrigoriev.maven.pom.EffectiveDependency;
import com.andreygrigoriev.maven.pom.InMemoryPomFetcher;
import com.andreygrigoriev.maven.pom.PomFetcher;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * One synthetic differential case, read from a text file under {@code src/test/resources/
 * differential}.
 *
 * <p>Format: lines starting with {@code #} before the first section describe the case. Sections
 * start with {@code === name}:
 *
 * <ul>
 *   <li>{@code === pom}: the root POM (exactly one);
 *   <li>{@code === repo}: a parent or BOM, served by coordinates (any number);
 *   <li>{@code === expect}: pinned results, one per line: {@code group:artifact version SOURCE
 *       [managedBy]}, {@code warning <substring>}, {@code no-warnings}, {@code no-dependencies},
 *       {@code failure <ExceptionSimpleName>};
 *   <li>{@code === intended-difference}: why the custom engine deliberately differs from Maven
 *       here. Parity is then not required; the expectations apply to the custom engine only.
 * </ul>
 */
record Fixture(
    String name,
    String description,
    String pom,
    List<String> repository,
    List<String> expectations,
    String intendedDifference) {

  static Fixture read(Path file) {
    List<String> lines;
    try {
      lines = Files.readAllLines(file);
    } catch (IOException ex) {
      throw new UncheckedIOException(ex);
    }
    StringBuilder description = new StringBuilder();
    String pom = null;
    List<String> repository = new ArrayList<>();
    List<String> expectations = new ArrayList<>();
    StringBuilder intended = null;
    String section = null;
    StringBuilder current = new StringBuilder();
    for (String line : lines) {
      if (line.startsWith("=== ")) {
        if ("pom".equals(section)) pom = current.toString();
        if ("repo".equals(section)) repository.add(current.toString());
        section = line.substring(4).trim();
        current = new StringBuilder();
        if ("intended-difference".equals(section)) intended = new StringBuilder();
        continue;
      }
      if (section == null) {
        if (line.startsWith("#")) description.append(line.substring(1).trim()).append(' ');
        continue;
      }
      switch (section) {
        case "pom", "repo" -> current.append(line).append('\n');
        case "expect" -> {
          if (!line.isBlank()) expectations.add(line.trim());
        }
        case "intended-difference" -> intended.append(line.trim()).append(' ');
        default -> throw new IllegalStateException("Unknown section " + section + " in " + file);
      }
    }
    if ("pom".equals(section)) pom = current.toString();
    if ("repo".equals(section)) repository.add(current.toString());
    if (pom == null) throw new IllegalStateException("No === pom section in " + file);
    String fileName = file.getFileName().toString();
    return new Fixture(
        fileName.substring(0, fileName.lastIndexOf('.')),
        description.toString().trim(),
        pom,
        repository,
        expectations,
        intended == null ? null : intended.toString().trim());
  }

  PomFetcher fetcher() {
    return InMemoryPomFetcher.fromXml(repository);
  }

  /** Checks the pinned expectations against one outcome; returns the mismatches. */
  List<String> check(Differential.Outcome outcome) {
    List<String> mismatches = new ArrayList<>();
    for (String expectation : expectations) {
      String[] parts = expectation.split("\\s+");
      switch (parts[0]) {
        case "failure" -> {
          if (outcome.failure() == null
              || !outcome.failure().getClass().getSimpleName().equals(parts[1])) {
            mismatches.add(expectation + " but got " + describe(outcome));
          }
        }
        case "warning" -> {
          String needle = expectation.substring("warning".length()).trim();
          if (outcome.failure() != null
              || outcome.result().warnings().stream().noneMatch(w -> w.contains(needle))) {
            mismatches.add(expectation + " but got " + describe(outcome));
          }
        }
        case "no-warnings" -> {
          if (outcome.failure() != null || !outcome.result().warnings().isEmpty()) {
            mismatches.add(expectation + " but got " + describe(outcome));
          }
        }
        case "no-dependencies" -> {
          if (outcome.failure() != null || !outcome.result().dependencies().isEmpty()) {
            mismatches.add(expectation + " but got " + describe(outcome));
          }
        }
        default -> {
          if (outcome.failure() != null || !matchesDependency(outcome, parts)) {
            mismatches.add(expectation + " but got " + describe(outcome));
          }
        }
      }
    }
    return mismatches;
  }

  private static boolean matchesDependency(Differential.Outcome outcome, String[] parts) {
    String[] ga = parts[0].split(":");
    for (EffectiveDependency dependency : outcome.result().dependencies()) {
      if (!dependency.groupId().equals(ga[0]) || !dependency.artifactId().equals(ga[1])) continue;
      if (!dependency.effectiveVersion().equals(parts[1])) continue;
      if (parts.length > 2 && !dependency.source().name().equals(parts[2])) continue;
      if (parts.length > 3
          && !dependency
              .managedBy()
              .map(c -> c.toCoordinateString().equals(parts[3]))
              .orElse(false)) {
        continue;
      }
      return true;
    }
    return false;
  }

  private static String describe(Differential.Outcome outcome) {
    return outcome.failure() != null
        ? "failure " + outcome.failure()
        : outcome.result().dependencies() + " warnings=" + outcome.result().warnings();
  }

  @Override
  public String toString() {
    return name;
  }
}
