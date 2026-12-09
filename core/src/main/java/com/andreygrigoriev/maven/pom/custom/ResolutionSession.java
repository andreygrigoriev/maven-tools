package com.andreygrigoriev.maven.pom.custom;

import com.andreygrigoriev.maven.model.MavenCoordinate;
import com.andreygrigoriev.maven.pom.FetchFailurePolicy;
import com.andreygrigoriev.maven.pom.ManagedDependency;
import com.andreygrigoriev.maven.pom.PomFetcher;
import com.andreygrigoriev.maven.pom.PomInputLimits;
import com.andreygrigoriev.maven.pom.PomResolutionTimeoutException;
import com.andreygrigoriev.maven.pom.raw.RawModel;
import com.andreygrigoriev.maven.pom.raw.RawPomParser;
import com.andreygrigoriev.maven.util.MavenCoordinateParser;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Request-local state of one resolution: fetching, budgets, memoization and warnings.
 *
 * <p>Each distinct parent or BOM is fetched and parsed once per resolution. An imported BOM's
 * effective management depends only on the BOM itself (never on the importer), so it is memoized by
 * coordinate as well; the Spring Boot BOM alone is imported through dozens of paths otherwise.
 *
 * @author Andrey Grigoriev
 * @since 3.4.0
 */
final class ResolutionSession {

  /** Wall-clock budget for one resolution, checked between operations. */
  static final Duration TIME_BUDGET = Duration.ofSeconds(60);

  private final PomFetcher fetcher;
  private final FetchFailurePolicy failurePolicy;
  private final List<String> warnings;
  private final long deadline;
  private final Map<String, RawModel> models = new HashMap<>();
  private final Map<String, List<ManagedDependency>> importedManagement = new HashMap<>();
  private long characters;
  private int errors;

  ResolutionSession(
      PomFetcher fetcher,
      FetchFailurePolicy failurePolicy,
      List<String> warnings,
      long rootCharacters,
      Duration timeBudget) {
    this.fetcher = fetcher;
    this.failurePolicy = failurePolicy;
    this.warnings = warnings;
    this.characters = rootCharacters;
    this.deadline = System.nanoTime() + timeBudget.toNanos();
  }

  void warn(String warning) {
    warnings.add(warning);
  }

  /**
   * Records a problem Maven treats as a model error (a cycle, an import without coordinates). The
   * resolution continues, but an imported BOM whose build recorded an error contributes nothing and
   * is not memoized, and the error propagates to every BOM importing it.
   */
  void error(String warning) {
    errors++;
    warn(warning);
  }

  int errors() {
    return errors;
  }

  void checkDeadline() {
    if (Thread.currentThread().isInterrupted() || System.nanoTime() > deadline) {
      throw new PomResolutionTimeoutException();
    }
  }

  /**
   * Loads a parent or BOM by coordinates. Unfetchable or unparseable models become an empty
   * placeholder plus a warning, as with the Maven engine.
   *
   * @throws IllegalArgumentException for coordinates that are not safe repository paths (including
   *     unresolved placeholders) and when the model or character budget is exceeded
   */
  RawModel load(MavenCoordinate coordinate) {
    checkDeadline();
    MavenCoordinateParser.validateRepositoryCoordinate(coordinate);
    String key = coordinate.toCoordinateString();
    RawModel existing = models.get(key);
    if (existing != null) return existing;
    if (models.size() >= PomInputLimits.MAX_MODELS) {
      throw new IllegalArgumentException(
          "POM resolution exceeds " + PomInputLimits.MAX_MODELS + " fetched models");
    }
    RawModel model = fetchAndParse(coordinate, key).orElse(null);
    if (model == null) {
      warn("Parent or imported BOM " + key + " could not be fetched");
      model = RawModel.placeholder(coordinate);
    }
    models.put(key, model);
    return model;
  }

  private Optional<RawModel> fetchAndParse(MavenCoordinate coordinate, String key) {
    Optional<String> xml;
    try {
      xml = fetcher.fetch(coordinate);
    } catch (RuntimeException ex) {
      RuntimeException escalated = failurePolicy.escalate(ex);
      if (escalated != null) throw escalated;
      warn("Could not fetch " + key + " (" + ex.getClass().getSimpleName() + ")");
      return Optional.empty();
    }
    if (xml.isEmpty()) return Optional.empty();
    characters += xml.get().length();
    if (characters > PomInputLimits.MAX_RESOLUTION_CHARS) {
      throw new IllegalArgumentException("POM resolution exceeds four MiB of model characters");
    }
    try {
      return Optional.of(RawPomParser.parse(xml.get()));
    } catch (IllegalArgumentException ex) {
      return Optional.empty();
    }
  }

  List<ManagedDependency> importedManagement(String coordinate) {
    return importedManagement.get(coordinate);
  }

  void rememberImportedManagement(String coordinate, List<ManagedDependency> management) {
    importedManagement.put(coordinate, List.copyOf(management));
  }
}
