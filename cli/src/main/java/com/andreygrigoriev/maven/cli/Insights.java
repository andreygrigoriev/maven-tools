package com.andreygrigoriev.maven.cli;

import com.andreygrigoriev.maven.model.MavenCoordinate;
import com.andreygrigoriev.maven.util.MavenCoordinateParser;
import com.andreygrigoriev.maven.version.VersionComparator;
import com.andreygrigoriev.maven.version.VersionType;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Maven Central dependency intelligence: latest versions by stability, version checks, upgrade
 * comparisons, release age and cadence, and project health audits with vulnerability and license
 * scans. Ported from maven-tools-mcp's tools {@code get_latest_version}, {@code
 * check_version_exists}, {@code check_multiple_dependencies}, {@code compare_dependency_versions},
 * {@code analyze_dependency_age}, {@code analyze_release_patterns} and {@code
 * analyze_project_health}, with the same thresholds and scores.
 *
 * @author Andrey Grigoriev
 * @since 0.2.0
 */
final class Insights {

  /** Which versions count as "latest". */
  enum Stability {
    ALL,
    STABLE_ONLY,
    PREFER_STABLE;

    static Stability parse(String value) {
      return switch (value.toLowerCase(Locale.ROOT).replace('_', '-')) {
        case "all" -> ALL;
        case "stable", "stable-only" -> STABLE_ONLY;
        case "prefer-stable" -> PREFER_STABLE;
        default ->
            throw new IllegalArgumentException(
                "--stability must be all, stable or prefer-stable: " + value);
      };
    }
  }

  static final String MAJOR = "major";
  static final String MINOR = "minor";
  static final String PATCH = "patch";
  static final String NONE = "none";

  private static final int DAYS_IN_MONTH = 30;
  private static final long MILLIS_PER_DAY = 86_400_000L;
  private static final int RELEASE_HISTORY_VERSIONS = 30;
  private static final int HEALTH_HISTORY_VERSIONS = 10;

  private final MavenRepository repository;
  private final Security security;
  private final VersionComparator versions = new VersionComparator();

  Insights(MavenRepository repository, Security security) {
    this.repository = repository;
    this.security = security;
  }

  // --- latest ---------------------------------------------------------------------------------

  /** Newest version of each release stage, plus any relocation (get_latest_version). */
  Tree latest(String dependency, Stability stability) {
    MavenCoordinate coordinate = MavenCoordinateParser.parse(dependency);
    String ga = ga(coordinate);
    List<String> all = repository.versions(coordinate);
    if (all.isEmpty()) return notFound(ga);
    Map<VersionType, String> byType = new EnumMap<>(VersionType.class);
    int stable = 0;
    for (String version : all) {
      VersionType type = versions.getVersionType(version);
      if (type == VersionType.STABLE) stable++;
      if (stability != Stability.STABLE_ONLY || type == VersionType.STABLE) {
        byType.putIfAbsent(type, version);
      }
    }
    String latestStable = byType.get(VersionType.STABLE);
    // A pre-release older than the latest stable is history, not an option.
    if (latestStable != null) {
      byType
          .entrySet()
          .removeIf(
              e ->
                  e.getKey() != VersionType.STABLE
                      && versions.compare(e.getValue(), latestStable) < 0);
    }
    String preferred =
        switch (stability) {
          case ALL -> all.getFirst();
          case STABLE_ONLY -> latestStable;
          case PREFER_STABLE -> latestStable != null ? latestStable : all.getFirst();
        };
    Tree tree =
        new Tree()
            .with("dependency", ga)
            .with("status", preferred == null ? "no_stable_version" : "success")
            .with("latest", preferred)
            .with("latestType", preferred == null ? null : versions.getVersionTypeString(preferred))
            .with("latestStable", latestStable)
            .with("latestRc", byType.get(VersionType.RC))
            .with("latestMilestone", byType.get(VersionType.MILESTONE))
            .with("latestBeta", byType.get(VersionType.BETA))
            .with("latestAlpha", byType.get(VersionType.ALPHA))
            .with("totalVersions", all.size())
            .with("stableVersions", stable);
    if (stability != Stability.STABLE_ONLY && hasVariants(all)) {
      tree.with(
          "note",
          "Versions span platform variants (e.g. -jre/-android); for an existing dependency use"
              + " compare to keep its variant");
    }
    return tree.with("relocation", relocation(coordinate));
  }

  // --- exists ---------------------------------------------------------------------------------

  /** Whether a version is published, and its stability (check_version_exists). */
  Tree exists(String dependency) {
    MavenCoordinate coordinate = MavenCoordinateParser.parse(dependency);
    if (coordinate.version() == null) {
      throw new IllegalArgumentException("exists needs groupId:artifactId:version: " + dependency);
    }
    List<String> all = repository.versions(coordinate);
    String version = coordinate.version();
    return new Tree()
        .with("dependency", ga(coordinate))
        .with("version", version)
        .with("exists", all.contains(version))
        .with("versionType", versions.getVersionTypeString(version))
        .with("stable", versions.isStableVersion(version))
        .with("artifactFound", !all.isEmpty());
  }

  // --- compare --------------------------------------------------------------------------------

  /** Current versus latest, with update type and vulnerabilities (compare_dependency_versions). */
  Tree compare(List<String> dependencies, Stability stability, boolean scanSecurity) {
    Map<String, Security.Assessment> assessments =
        scanSecurity ? security.scanAll(versioned(dependencies)) : Map.of();
    List<Tree> results =
        Batch.map(
            dependencies,
            dependency -> compareOne(dependency, stability, assessments),
            ex -> error(null, ex));
    Map<String, Integer> counts = new LinkedHashMap<>();
    for (String type : List.of(MAJOR, MINOR, PATCH, NONE)) counts.put(type, 0);
    for (Tree result : results) {
      if ("success".equals(result.get("status"))) {
        counts.computeIfPresent((String) result.get("updateType"), (_, n) -> n + 1);
      }
    }
    results = labeled(dependencies, results);
    return new Tree()
        .with("comparisonDate", Instant.now().toString())
        .with("dependencies", results)
        .with(
            "updateSummary",
            new Tree()
                .with("majorUpdates", counts.get(MAJOR))
                .with("minorUpdates", counts.get(MINOR))
                .with("patchUpdates", counts.get(PATCH))
                .with("noUpdates", counts.get(NONE)))
        .with("securitySummary", scanSecurity ? Security.summary(assessments) : null);
  }

  private Tree compareOne(
      String dependency, Stability stability, Map<String, Security.Assessment> assessments) {
    MavenCoordinate coordinate = MavenCoordinateParser.parse(dependency);
    String current = coordinate.version();
    // prefer-stable: a stable current version is only compared with stable releases.
    boolean stableOnly =
        stability == Stability.STABLE_ONLY
            || (stability == Stability.PREFER_STABLE
                && current != null
                && versions.isStableVersion(current));
    String latest = latestCompatible(coordinate, stableOnly);
    Tree tree = new Tree().with("dependency", ga(coordinate)).with("currentVersion", current);
    if (latest == null) return tree.with("status", "not_found").with("error", "No versions found");
    if (current == null) {
      return tree.with("status", "no_current_version")
          .with("latestVersion", latest)
          .with("relocation", relocation(coordinate));
    }
    String updateType = versions.determineUpdateType(current, latest);
    boolean available = versions.compare(current, latest) < 0;
    tree.with("status", "success")
        .with("latestVersion", latest)
        .with("latestType", versions.getVersionTypeString(latest))
        .with("updateType", updateType)
        .with("updateAvailable", available)
        .with(
            "sameMajorStableFallback", sameMajorFallback(coordinate, current, latest, stableOnly));
    Security.Assessment assessment = assessments.get(coordinate.toCoordinateString());
    if (assessment != null) tree.with("security", assessment.toTree());
    if (available) tree.with("docsQuery", migrationQuery(coordinate, updateType));
    return tree.with("relocation", relocation(coordinate));
  }

  private Tree sameMajorFallback(
      MavenCoordinate coordinate, String current, String latest, boolean stableOnly) {
    if (!stableOnly || !MAJOR.equals(versions.determineUpdateType(current, latest))) {
      return null;
    }
    Integer major = major(current);
    if (major == null) return null;
    for (String candidate : repository.versions(coordinate)) {
      if (candidate.equals(current)) break;
      if (!versions.isStableVersion(candidate)
          || !versions.preservesReleaseVariant(current, candidate)
          || !major.equals(major(candidate))
          || versions.compare(current, candidate) >= 0) {
        continue;
      }
      String type = versions.determineUpdateType(current, candidate);
      if (MINOR.equals(type) || PATCH.equals(type)) {
        return new Tree().with("version", candidate).with("updateType", type);
      }
    }
    return null;
  }

  // --- age ------------------------------------------------------------------------------------

  /** Days since the latest release and a freshness class (analyze_dependency_age). */
  Tree age(String dependency, Integer maxAgeDays) {
    MavenCoordinate coordinate = MavenCoordinateParser.parse(dependency);
    String ga = ga(coordinate);
    List<Release> releases = releases(coordinate, 1);
    if (releases.isEmpty()) return notFound(ga);
    Release latest = releases.getFirst();
    long days = daysSince(latest.publishedAt());
    Age age = Age.classify(days);
    String recommendation = age.recommendation;
    if (maxAgeDays != null && days > maxAgeDays) {
      recommendation =
          "Exceeds specified age threshold of " + maxAgeDays + " days - " + recommendation;
    }
    Tree tree =
        new Tree()
            .with("dependency", ga)
            .with("latestVersion", latest.version())
            .with("ageClassification", age.label)
            .with("daysSinceLastRelease", days)
            .with("lastReleaseDate", Instant.ofEpochMilli(latest.publishedAt()).toString())
            .with("ageDescription", describeAge(days))
            .with("recommendation", recommendation);
    if (age == Age.AGING || age == Age.STALE) {
      tree.with("docsQuery", modernizationQuery(coordinate, age));
    }
    return tree;
  }

  enum Age {
    FRESH("fresh", 0, "Recently updated - safe to use latest version"),
    CURRENT("current", 10, "Actively maintained - consider updating if needed"),
    AGING("aging", 30, "Consider checking for updates or alternatives"),
    STALE("stale", 60, "Review for continued maintenance and consider alternatives");

    final String label;
    final int penalty;
    final String recommendation;

    Age(String label, int penalty, String recommendation) {
      this.label = label;
      this.penalty = penalty;
      this.recommendation = recommendation;
    }

    static Age classify(long days) {
      if (days <= 30) return FRESH;
      if (days <= 180) return CURRENT;
      if (days <= 730) return AGING;
      return STALE;
    }
  }

  private static String describeAge(long days) {
    if (days <= 1) return "Released today or yesterday";
    if (days <= 7) return "Released " + days + " days ago";
    if (days <= 30) return "Released " + plural(days / 7, "week") + " ago";
    if (days <= 365) return "Released " + plural(days / 30, "month") + " ago";
    return "Released " + plural(days / 365, "year") + " ago";
  }

  private static String plural(long n, String unit) {
    return n + " " + unit + (n == 1 ? "" : "s");
  }

  // --- releases -------------------------------------------------------------------------------

  /** Release cadence, consistency and a next-release estimate (analyze_release_patterns). */
  Tree releasePatterns(String dependency, int months) {
    MavenCoordinate coordinate = MavenCoordinateParser.parse(dependency);
    String ga = ga(coordinate);
    List<Release> all = releases(coordinate, RELEASE_HISTORY_VERSIONS);
    if (all.isEmpty()) return notFound(ga);
    Instant now = Instant.now();
    Instant cutoff = now.minus((long) months * DAYS_IN_MONTH, ChronoUnit.DAYS);
    List<Release> analyzed =
        all.stream().filter(r -> Instant.ofEpochMilli(r.publishedAt()).isAfter(cutoff)).toList();
    if (analyzed.isEmpty()) analyzed = all.stream().limit(10).toList();

    List<Long> intervals = new ArrayList<>();
    for (int i = 1; i < analyzed.size(); i++) {
      long days =
          (analyzed.get(i - 1).publishedAt() - analyzed.get(i).publishedAt()) / MILLIS_PER_DAY;
      if (days > 0) intervals.add(days);
    }
    double average = 0;
    long max = 0;
    long min = 0;
    if (!intervals.isEmpty()) {
      var stats = intervals.stream().mapToLong(Long::longValue).summaryStatistics();
      average = stats.getAverage();
      max = stats.getMax();
      min = stats.getMin();
    }
    double velocity = average > 0 ? DAYS_IN_MONTH / average : 0;
    Instant last = Instant.ofEpochMilli(analyzed.getFirst().publishedAt());
    long sinceLast = Duration.between(last, now).toDays();
    String maintenance = maintenanceLevel(velocity, sinceLast);
    String consistency = consistency(average, max, min);
    List<Tree> recent =
        analyzed.stream()
            .limit(10)
            .map(
                r ->
                    new Tree()
                        .with("version", r.version())
                        .with("releaseDate", Instant.ofEpochMilli(r.publishedAt()).toString()))
            .toList();
    return new Tree()
        .with("dependency", ga)
        .with("versionsAnalyzed", analyzed.size())
        .with("timeSpanMonths", months)
        .with("averageDaysBetweenReleases", round(average))
        .with("releaseVelocity", round(velocity))
        .with("maintenanceLevel", maintenance)
        .with("releaseConsistency", consistency)
        .with("lastReleaseDate", last.toString())
        .with("nextReleasePrediction", predictNextRelease(average, sinceLast, consistency))
        .with("recentReleases", recent)
        .with("recommendation", releaseRecommendation(maintenance));
  }

  private static String maintenanceLevel(double perMonth, long daysSinceLast) {
    if (daysSinceLast > 365) return "inactive";
    if (perMonth >= 2.0) return "active";
    if (perMonth >= 0.5) return "moderate";
    if (perMonth >= 0.1) return "slow";
    return "inactive";
  }

  private static String consistency(double average, long max, long min) {
    if (average == 0) return "erratic";
    double variance = (max - min) / average;
    if (variance <= 0.5) return "very_consistent";
    if (variance <= 1.0) return "consistent";
    if (variance <= 2.0) return "variable";
    return "erratic";
  }

  private static String predictNextRelease(double average, long sinceLast, String consistency) {
    if (average == 0) return "Unable to predict - insufficient release history";
    long expected = Math.round(average);
    long overdue = sinceLast - expected;
    if ("erratic".equals(consistency)) return "Unpredictable release schedule";
    if (overdue > expected / 2) return "Overdue - expected " + overdue + " days ago";
    if (overdue > 0) return "Due soon - typically releases every " + expected + " days";
    long remaining = expected - sinceLast;
    if (remaining <= 7) return "Expected within the next week";
    if (remaining <= 30) return "Expected in " + remaining + " days";
    return "Expected in " + plural(remaining / 30, "month");
  }

  private static String releaseRecommendation(String maintenance) {
    return switch (maintenance) {
      case "active" -> "Well-maintained dependency with active development - safe to use";
      case "moderate" -> "Regularly maintained - good choice for production use";
      case "slow" ->
          "Slowly maintained - monitor for updates and consider alternatives for critical projects";
      default -> "Minimal maintenance activity - evaluate alternatives and migration plan";
    };
  }

  // --- health ---------------------------------------------------------------------------------

  /** A single dependency's audit target: the version scanned and the latest per the filter. */
  private record Target(
      MavenCoordinate coordinate,
      String current,
      String scanned,
      String latest,
      String note,
      Tree failure) {}

  /** Freshness, maintenance, vulnerabilities and licenses (analyze_project_health). */
  Tree health(
      List<String> dependencies,
      Integer maxAgeDays,
      Stability stability,
      boolean scanSecurity,
      boolean scanLicenses) {
    if (dependencies.isEmpty()) throw new IllegalArgumentException("no dependencies to analyze");
    List<Target> targets =
        Batch.map(
            dependencies,
            dependency -> target(dependency, stability),
            ex -> new Target(null, null, null, null, null, error(null, ex)));
    List<MavenCoordinate> scanned = new ArrayList<>();
    for (Target t : targets) {
      if (t.failure() == null) {
        scanned.add(
            MavenCoordinate.of(t.coordinate().groupId(), t.coordinate().artifactId(), t.scanned()));
      }
    }
    Map<String, Security.Assessment> assessments =
        scanSecurity ? security.scanAll(scanned) : Map.of();
    Map<String, List<MavenRepository.License>> licenses = new LinkedHashMap<>();
    if (scanLicenses) {
      List<MavenCoordinate> distinct = scanned.stream().distinct().toList();
      List<List<MavenRepository.License>> found =
          Batch.map(distinct, repository::licenses, _ -> List.of());
      for (int i = 0; i < distinct.size(); i++) {
        licenses.put(distinct.get(i).toCoordinateString(), found.get(i));
      }
    }
    List<Tree> analyses =
        Batch.map(
            targets,
            t -> healthOne(t, maxAgeDays, scanSecurity, scanLicenses, assessments, licenses),
            ex -> error(null, ex));
    analyses = labeled(dependencies, analyses);

    Tree securityFindings = null;
    if (scanSecurity) {
      Tree summary = Security.summary(assessments);
      securityFindings =
          new Tree()
              .with("vulnerableCount", summary.get("vulnerableDependencies"))
              .with("criticalCount", summary.get("criticalCount"))
              .with("highCount", summary.get("highCount"))
              .with("unknownCount", summary.get("unknownDependencies"))
              .with("requiresAction", summary.get("actionRequired"))
              .with("urgentActions", summary.get("urgentActions"));
    }
    Tree licenseFindings = scanLicenses ? licenseFindings(licenses) : null;
    return summarizeHealth(analyses, maxAgeDays, securityFindings, licenseFindings);
  }

  private Target target(String dependency, Stability stability) {
    MavenCoordinate coordinate = MavenCoordinateParser.parse(dependency);
    String current = coordinate.version();
    List<String> all = repository.versions(coordinate);
    if (all.isEmpty()) {
      return new Target(
          coordinate,
          current,
          null,
          null,
          null,
          new Tree()
              .with("dependency", dependency)
              .with("status", "not_found")
              .with("error", "Dependency not found in the repository"));
    }
    if (current != null && !all.contains(current)) {
      return new Target(
          coordinate,
          current,
          null,
          null,
          null,
          new Tree()
              .with("dependency", dependency)
              .with("status", "error")
              .with(
                  "error",
                  "Version "
                      + current
                      + " of "
                      + ga(coordinate)
                      + " does not exist in the repository"));
    }
    String latest = latestCompatible(coordinate, stability != Stability.ALL);
    String note = null;
    if (latest == null && stability != Stability.STABLE_ONLY) {
      latest = latestCompatible(coordinate, false);
      note = "No stable release exists; the newest pre-release is used as latest";
    }
    if (current != null) {
      if (latest == null) note = "No stable release available for --stability stable";
      return new Target(coordinate, current, current, latest, note, null);
    }
    if (latest == null) {
      return new Target(
          coordinate,
          null,
          null,
          null,
          null,
          new Tree()
              .with("dependency", dependency)
              .with("status", "no_stable_version")
              .with(
                  "error", "No stable version exists and --stability stable; nothing was scanned"));
    }
    return new Target(coordinate, null, latest, latest, note, null);
  }

  private Tree healthOne(
      Target target,
      Integer maxAgeDays,
      boolean scanSecurity,
      boolean scanLicenses,
      Map<String, Security.Assessment> assessments,
      Map<String, List<MavenRepository.License>> licensesByKey) {
    if (target.failure() != null) return target.failure();
    MavenCoordinate coordinate = target.coordinate();
    String ga = ga(coordinate);
    String scannedKey = ga + ":" + target.scanned();
    List<Release> recent = releases(coordinate, HEALTH_HISTORY_VERSIONS);
    if (recent.isEmpty()) {
      return new Tree().with("status", "not_found").with("error", "No release dates available");
    }
    List<String> notes = new ArrayList<>();
    if (target.note() != null) notes.add(target.note());
    Release latest = target.latest() == null ? null : release(coordinate, recent, target.latest());
    if (latest == null) {
      latest = recent.getFirst();
      if (target.latest() != null) {
        notes.add(
            "Release date of "
                + target.latest()
                + " unavailable; freshness is based on the newest published version "
                + latest.version());
      }
    }
    long days = daysSince(latest.publishedAt());
    Age age = Age.classify(days);
    String maintenance = recentMaintenance(recent);
    Security.Assessment assessment = null;
    if (scanSecurity) {
      assessment = assessments.get(scannedKey);
      if (assessment == null)
        assessment = Security.Assessment.unknown("Security assessment unavailable");
    }
    List<MavenRepository.License> licenses =
        scanLicenses ? licensesByKey.getOrDefault(scannedKey, List.of()) : List.of();
    int freshness =
        Math.max(0, 100 - age.penalty - (maxAgeDays != null && days > maxAgeDays ? 20 : 0));
    int maintenanceScore = 100 - maintenancePenalty(maintenance);
    int score =
        (scanSecurity || scanLicenses)
            ? (int)
                Math.round(
                    freshness * 0.30
                        + maintenanceScore * 0.25
                        + securityScore(assessment) * 0.35
                        + licenseScore(licenses) * 0.10)
            : Math.max(
                0,
                100
                    - age.penalty
                    - maintenancePenalty(maintenance)
                    - (maxAgeDays != null && days > maxAgeDays ? 20 : 0));
    Tree tree =
        new Tree()
            .with("status", "success")
            .with("currentVersion", target.current())
            .with("scannedVersion", target.scanned())
            .with("latestVersion", target.latest())
            .with("ageClassification", age.label)
            .with("daysSinceRelease", days)
            .with("healthScore", score)
            .with("maintenanceLevel", maintenance);
    if (target.current() != null && target.latest() != null) {
      String updateType = versions.determineUpdateType(target.current(), target.latest());
      boolean available = versions.compare(target.current(), target.latest()) < 0;
      tree.with("updateAvailable", available).with("updateType", updateType);
      Release current = release(coordinate, recent, target.current());
      if (current != null) tree.with("currentVersionAgeDays", daysSince(current.publishedAt()));
      if (available) tree.with("docsQuery", migrationQuery(coordinate, updateType));
    }
    if (!tree.containsKey("docsQuery") && (age == Age.AGING || age == Age.STALE)) {
      tree.with("docsQuery", modernizationQuery(coordinate, age));
    }
    if (assessment != null) tree.with("security", assessment.toTree());
    if (scanLicenses) {
      tree.with(
          "licenses",
          licenses.stream()
              .map(
                  l ->
                      new Tree()
                          .with("name", l.name())
                          .with("url", l.url())
                          .with("category", LicenseCategory.of(l.name())))
              .toList());
    }
    return tree.with("note", notes.isEmpty() ? null : String.join("; ", notes))
        .with("relocation", relocation(coordinate));
  }

  private static int maintenancePenalty(String maintenance) {
    return switch (maintenance) {
      case "moderate" -> 15;
      case "slow" -> 40;
      default -> 0;
    };
  }

  private static String recentMaintenance(List<Release> recent) {
    long sixMonthsAgo = Instant.now().minus(6L * DAYS_IN_MONTH, ChronoUnit.DAYS).toEpochMilli();
    long count = recent.stream().filter(r -> r.publishedAt() > sixMonthsAgo).count();
    if (count >= 3) return "active";
    if (count >= 1) return "moderate";
    return "slow";
  }

  private static int securityScore(Security.Assessment assessment) {
    if (assessment == null) return 100;
    return switch (assessment.status()) {
      case OK -> 100;
      case UNKNOWN -> 70;
      case VULNERABLE ->
          Math.max(
              0,
              100
                  - assessment.count(Security.Severity.CRITICAL) * 40
                  - assessment.count(Security.Severity.HIGH) * 25);
    };
  }

  enum LicenseCategory {
    PERMISSIVE,
    WEAK_COPYLEFT,
    STRONG_COPYLEFT,
    UNKNOWN;

    static LicenseCategory of(String name) {
      if (name == null || name.isBlank()) return UNKNOWN;
      String lower = name.toLowerCase(Locale.ROOT);
      for (String p :
          List.of(
              "apache",
              "mit",
              "bsd",
              "isc",
              "unlicense",
              "cc0",
              "wtfpl",
              "zlib",
              "public domain")) {
        if (lower.contains(p)) return PERMISSIVE;
      }
      for (String p :
          List.of(
              "lgpl",
              "lesser general public",
              "library general public",
              "mpl",
              "mozilla",
              "epl",
              "eclipse",
              "cddl",
              "common development and distribution")) {
        if (lower.contains(p)) return WEAK_COPYLEFT;
      }
      for (String p : List.of("gpl", "general public license", "agpl", "affero")) {
        if (lower.contains(p)) return STRONG_COPYLEFT;
      }
      return UNKNOWN;
    }
  }

  private static int licenseScore(List<MavenRepository.License> licenses) {
    if (licenses.isEmpty()) return 50;
    if (licenses.stream()
        .anyMatch(l -> LicenseCategory.of(l.name()) == LicenseCategory.STRONG_COPYLEFT)) {
      return 30;
    }
    return licenses.stream()
            .allMatch(l -> LicenseCategory.of(l.name()) == LicenseCategory.PERMISSIVE)
        ? 100
        : 70;
  }

  private static Tree licenseFindings(Map<String, List<MavenRepository.License>> licenses) {
    int permissive = 0;
    List<String> flagged = new ArrayList<>();
    List<String> missing = new ArrayList<>();
    for (Map.Entry<String, List<MavenRepository.License>> entry : licenses.entrySet()) {
      if (entry.getValue().isEmpty()) {
        missing.add(entry.getKey());
        continue;
      }
      MavenRepository.License first = entry.getValue().getFirst();
      switch (LicenseCategory.of(first.name())) {
        case PERMISSIVE -> permissive++;
        case WEAK_COPYLEFT, STRONG_COPYLEFT ->
            flagged.add(entry.getKey() + " (" + first.name() + ")");
        case UNKNOWN -> missing.add(entry.getKey());
      }
    }
    return new Tree()
        .with("permissiveCount", permissive)
        .with("copyleftCount", flagged.size())
        .with("unknownCount", missing.size())
        .with("flaggedDependencies", flagged)
        .with("missingLicenses", missing)
        .with("needsReview", !flagged.isEmpty() || !missing.isEmpty());
  }

  private Tree summarizeHealth(
      List<Tree> analyses, Integer maxAgeDays, Tree securityFindings, Tree licenseFindings) {
    List<Tree> ok = analyses.stream().filter(a -> "success".equals(a.get("status"))).toList();
    Tree tree = new Tree();
    if (ok.isEmpty()) {
      return tree.with("overallHealth", "unknown")
          .with("totalDependencies", analyses.size())
          .with("analyzedSuccessfully", 0)
          .with("failed", analyses.size())
          .with("dependencies", analyses)
          .with("recommendations", List.of("Unable to analyze any dependencies"))
          .with("securityFindings", securityFindings)
          .with("licenseFindings", licenseFindings);
    }
    double average = ok.stream().mapToInt(a -> (int) a.get("healthScore")).average().orElse(0);
    Map<String, Long> ageCounts = new LinkedHashMap<>();
    for (Age age : Age.values()) ageCounts.put(age.label, 0L);
    ok.forEach(a -> ageCounts.merge((String) a.get("ageClassification"), 1L, Long::sum));
    long active = ok.stream().filter(a -> "active".equals(a.get("maintenanceLevel"))).count();

    List<String> recommendations = new ArrayList<>();
    if (securityFindings != null && Boolean.TRUE.equals(securityFindings.get("requiresAction"))) {
      recommendations.add(
          "URGENT: "
              + securityFindings.get("vulnerableCount")
              + " dependencies have security vulnerabilities");
    }
    if (licenseFindings != null) {
      int copyleft = (int) licenseFindings.get("copyleftCount");
      int unknown = (int) licenseFindings.get("unknownCount");
      if (copyleft > 0)
        recommendations.add("Review " + copyleft + " dependencies with copyleft licenses");
      if (unknown > 0)
        recommendations.add("Check license information for " + unknown + " dependencies");
    }
    List<Tree> relocated = ok.stream().filter(a -> a.get("relocation") != null).toList();
    if (!relocated.isEmpty()) {
      Tree first = relocated.getFirst();
      recommendations.add(
          relocated.size()
              + (relocated.size() == 1 ? " dependency is" : " dependencies are")
              + " relocated to new coordinates (for example "
              + gaOf((String) first.get("dependency"))
              + " -> "
              + ((Tree) first.get("relocation")).get("coordinate")
              + "); switching groupId/artifactId may require code changes");
    }
    long stale = ageCounts.get(Age.STALE.label);
    long aging = ageCounts.get(Age.AGING.label);
    if (stale > 0) recommendations.add("Review " + stale + " stale dependencies for alternatives");
    if (aging > ok.size() / 2) recommendations.add("Consider updating aging dependencies");
    if (active < ok.size() / 2) {
      recommendations.add("Monitor maintenance activity for slower-updated dependencies");
    }
    if (maxAgeDays != null && stale + aging > 0) {
      recommendations.add(
          "Found "
              + (stale + aging)
              + " dependencies exceeding your "
              + maxAgeDays
              + "-day age threshold");
    }
    return tree.with("overallHealth", overallHealth(average))
        .with("averageHealthScore", (int) Math.round(average))
        .with("totalDependencies", analyses.size())
        .with("analyzedSuccessfully", ok.size())
        .with("failed", analyses.size() - ok.size())
        .with(
            "ageDistribution",
            new Tree()
                .with("fresh", ageCounts.get("fresh"))
                .with("current", ageCounts.get("current"))
                .with("aging", aging)
                .with("stale", stale))
        .with("recommendations", recommendations)
        .with("securityFindings", securityFindings)
        .with("licenseFindings", licenseFindings)
        .with("dependencies", analyses);
  }

  private static String overallHealth(double average) {
    if (average >= 80) return "excellent";
    if (average >= 65) return "good";
    if (average >= 50) return "fair";
    return "poor";
  }

  // --- shared ---------------------------------------------------------------------------------

  /** A published version and its publish time. */
  record Release(String version, long publishedAt) {}

  /** The newest {@code limit} versions that have a publish time, newest first. */
  private List<Release> releases(MavenCoordinate coordinate, int limit) {
    List<String> recent = repository.versions(coordinate).stream().limit(limit).toList();
    List<Optional<Long>> times =
        Batch.map(recent, v -> repository.publishedAt(coordinate, v), _ -> Optional.empty());
    List<Release> out = new ArrayList<>();
    for (int i = 0; i < recent.size(); i++) {
      Optional<Long> time = times.get(i);
      if (time.isPresent() && time.get() > 0) out.add(new Release(recent.get(i), time.get()));
    }
    return out;
  }

  private Release release(MavenCoordinate coordinate, List<Release> recent, String version) {
    for (Release r : recent) if (r.version().equals(version)) return r;
    try {
      return repository
          .publishedAt(coordinate, version)
          .filter(t -> t > 0)
          .map(t -> new Release(version, t))
          .orElse(null);
    } catch (RuntimeException ex) {
      return null;
    }
  }

  /** Newest version (stable only if asked) that keeps the coordinate's platform variant. */
  String latestCompatible(MavenCoordinate coordinate, boolean stableOnly) {
    for (String candidate : repository.versions(coordinate)) {
      if (stableOnly && !versions.isStableVersion(candidate)) continue;
      if (coordinate.version() != null
          && !versions.preservesReleaseVariant(coordinate.version(), candidate)) {
        continue;
      }
      return candidate;
    }
    return null;
  }

  /** Best-effort relocation of the newest version to other coordinates; never fails a command. */
  Tree relocation(MavenCoordinate coordinate) {
    try {
      List<String> all = repository.versions(coordinate);
      if (all.isEmpty()) return null;
      Optional<MavenRepository.Relocation> found =
          repository.relocation(
              MavenCoordinate.of(coordinate.groupId(), coordinate.artifactId(), all.getFirst()));
      if (found.isEmpty()) return null;
      MavenRepository.Relocation r = found.get();
      if (r.groupId().equals(coordinate.groupId())
          && r.artifactId().equals(coordinate.artifactId())) {
        return null;
      }
      String latest =
          repository.versions(MavenCoordinate.of(r.groupId(), r.artifactId())).stream()
              .filter(versions::isStableVersion)
              .findFirst()
              .orElse(null);
      return new Tree()
          .with("coordinate", r.coordinate())
          .with("version", r.version())
          .with("latestVersion", latest)
          .with("message", r.message());
    } catch (RuntimeException ex) {
      return null;
    }
  }

  private Integer major(String version) {
    int[] parts = versions.parseVersion(version).numericParts();
    return parts.length > 0 ? parts[0] : null;
  }

  private boolean hasVariants(List<String> all) {
    return all.stream().limit(50).anyMatch(v -> versions.getReleaseVariant(v) != null);
  }

  private static List<MavenCoordinate> versioned(List<String> dependencies) {
    List<MavenCoordinate> out = new ArrayList<>();
    for (String dependency : dependencies) {
      try {
        MavenCoordinate c = MavenCoordinateParser.parse(dependency);
        if (c.version() != null)
          out.add(MavenCoordinate.of(c.groupId(), c.artifactId(), c.version()));
      } catch (RuntimeException ignored) {
        // reported per dependency
      }
    }
    return out;
  }

  private static long daysSince(long epochMillis) {
    return ChronoUnit.DAYS.between(Instant.ofEpochMilli(epochMillis), Instant.now());
  }

  private static double round(double value) {
    return Math.round(value * 100) / 100.0;
  }

  static String ga(MavenCoordinate c) {
    return c.groupId() + ":" + c.artifactId();
  }

  private static String gaOf(String dependency) {
    String[] parts = dependency.split(":");
    return parts.length >= 2 ? parts[0] + ":" + parts[1] : dependency;
  }

  private static Tree notFound(String ga) {
    return new Tree()
        .with("dependency", ga)
        .with("status", "not_found")
        .with("error", "No Maven artifact found for " + ga);
  }

  /** Each result with its {@code dependency} first: the result's own, else the input's. */
  static List<Tree> labeled(List<String> dependencies, List<Tree> results) {
    List<Tree> out = new ArrayList<>();
    for (int i = 0; i < results.size(); i++) {
      Tree result = results.get(i);
      Object own = result.get("dependency");
      Tree tree = new Tree().with("dependency", own != null ? own : dependencies.get(i));
      result.forEach(tree::putIfAbsent);
      out.add(tree);
    }
    return out;
  }

  static Tree error(String dependency, RuntimeException ex) {
    return new Tree()
        .with("dependency", dependency)
        .with("status", "error")
        .with("error", ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName());
  }

  /** A Context7 query worth running before an upgrade (see {@code maven-tools docs}). */
  static String migrationQuery(MavenCoordinate c, String updateType) {
    return MAJOR.equals(updateType)
        ? c.artifactId() + " migration guide breaking changes"
        : c.artifactId() + " upgrade guide";
  }

  private static String modernizationQuery(MavenCoordinate c, Age age) {
    return age == Age.STALE
        ? c.artifactId() + " alternatives replacements deprecated"
        : c.artifactId() + " modern usage best practices";
  }
}
