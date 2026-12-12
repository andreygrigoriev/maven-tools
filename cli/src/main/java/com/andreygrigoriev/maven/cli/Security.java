package com.andreygrigoriev.maven.cli;

import com.andreygrigoriev.maven.model.MavenCoordinate;
import com.andreygrigoriev.maven.util.MavenCoordinateParser;
import com.andreygrigoriev.maven.version.VersionComparator;
import java.net.URI;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import us.springett.cvss.Cvss;

/**
 * Known-vulnerability assessments from <a href="https://osv.dev">OSV.dev</a>, scored from the
 * advisories' CVSS vectors, with a verified fixed version: the lowest published, compatible newer
 * version that OSV reports clean. A failed query yields {@link Status#UNKNOWN}, never a clean
 * result. Ported from maven-tools-mcp's {@code VulnerabilityService}.
 *
 * @author Andrey Grigoriev
 * @since 0.2.0
 */
final class Security {

  private static final URI OSV = URI.create("https://api.osv.dev/v1/");
  private static final VersionComparator VERSIONS = new VersionComparator();
  private static final int MAX_FIX_VERIFICATIONS = 3;
  private static final int MAX_BATCH_QUERIES = 1000;
  private static final int MAX_DETAILED = 5;

  enum Status {
    OK,
    VULNERABLE,
    UNKNOWN
  }

  /** Severity, most severe first. */
  enum Severity {
    CRITICAL,
    HIGH,
    MEDIUM,
    LOW,
    UNKNOWN;

    static Severity fromCvss(double score) {
      if (score >= 9.0) return CRITICAL;
      if (score >= 7.0) return HIGH;
      if (score >= 4.0) return MEDIUM;
      if (score >= 0.1) return LOW;
      return UNKNOWN;
    }
  }

  /** One advisory affecting the scanned version. */
  record Vulnerability(
      String id, Severity severity, double cvssScore, String summary, String url) {}

  /** The assessment of one version. */
  record Assessment(
      Status status,
      List<Vulnerability> vulnerabilities,
      Severity maxSeverity,
      String fixedInVersion,
      String recommendation) {

    static Assessment clean() {
      return new Assessment(Status.OK, List.of(), null, null, null);
    }

    static Assessment unknown(String reason) {
      return new Assessment(Status.UNKNOWN, List.of(), null, null, reason);
    }

    int count() {
      return vulnerabilities.size();
    }

    List<String> ids(Severity severity) {
      return vulnerabilities.stream()
          .filter(v -> v.severity() == severity)
          .map(Vulnerability::id)
          .toList();
    }

    int count(Severity severity) {
      return ids(severity).size();
    }

    /** Critical or high findings. */
    boolean requiresAction() {
      return status == Status.VULNERABLE
          && (maxSeverity == Severity.CRITICAL || maxSeverity == Severity.HIGH);
    }

    Tree toTree() {
      Tree tree = new Tree().with("status", status).with("maxSeverity", maxSeverity);
      if (status == Status.VULNERABLE) {
        tree.with("vulnerabilityCount", count())
            .with("criticalIds", ids(Severity.CRITICAL))
            .with("highIds", ids(Severity.HIGH))
            .with("mediumCount", count(Severity.MEDIUM))
            .with("lowCount", count(Severity.LOW))
            .with("unknownSeverityCount", count(Severity.UNKNOWN));
      }
      tree.with("fixedInVersion", fixedInVersion).with("recommendation", recommendation);
      // Details only while short: a badly outdated library can have dozens of advisories.
      if (!vulnerabilities.isEmpty() && vulnerabilities.size() <= MAX_DETAILED) {
        tree.with(
            "vulnerabilities",
            vulnerabilities.stream()
                .map(
                    v ->
                        new Tree()
                            .with("id", v.id())
                            .with("severity", v.severity())
                            .with("cvssScore", v.cvssScore() > 0 ? v.cvssScore() : null)
                            .with("summary", v.summary())
                            .with("url", v.url()))
                .toList());
      }
      return tree;
    }
  }

  private final Web web;
  private final MavenRepository repository;
  private final Map<String, Optional<List<Object>>> responses = new ConcurrentHashMap<>();

  Security(Web web, MavenRepository repository) {
    this.web = web;
    this.repository = repository;
  }

  /** Assesses one version. */
  Assessment scan(MavenCoordinate coordinate) {
    if (coordinate.version() == null || coordinate.version().isBlank()) {
      return Assessment.unknown("Version required for vulnerability scanning");
    }
    try {
      MavenCoordinateParser.validateRepositoryCoordinate(coordinate);
      List<Object> findings = active(query(coordinate));
      if (findings.isEmpty()) return Assessment.clean();
      List<Vulnerability> vulnerabilities =
          findings.stream()
              .map(Security::vulnerability)
              .sorted(Comparator.comparing(Vulnerability::severity))
              .toList();
      Severity max = vulnerabilities.getFirst().severity();
      String fix = verifiedFix(coordinate, findings);
      return new Assessment(Status.VULNERABLE, vulnerabilities, max, fix, recommendation(max, fix));
    } catch (RuntimeException ex) {
      return Assessment.unknown("Security check unavailable (" + ex.getMessage() + ")");
    }
  }

  /** Assesses many versions, keyed by {@code g:a:v}; a batch query first skips clean ones. */
  Map<String, Assessment> scanAll(List<MavenCoordinate> coordinates) {
    List<MavenCoordinate> distinct = coordinates.stream().distinct().toList();
    Set<String> clean = prefilterClean(distinct);
    Map<String, Assessment> results = new LinkedHashMap<>();
    List<MavenCoordinate> remaining = new ArrayList<>();
    for (MavenCoordinate c : distinct) {
      if (clean.contains(c.toCoordinateString())) {
        results.put(c.toCoordinateString(), Assessment.clean());
      } else {
        remaining.add(c);
      }
    }
    List<Assessment> scanned =
        Batch.map(remaining, this::scan, ex -> Assessment.unknown(ex.getMessage()));
    for (int i = 0; i < remaining.size(); i++) {
      results.put(remaining.get(i).toCoordinateString(), scanned.get(i));
    }
    return results;
  }

  /** Per-version summary, as reported by {@code compare} and {@code health}. */
  static Tree summary(Map<String, Assessment> assessments) {
    int vulnerable = 0, clean = 0, unknown = 0, total = 0, critical = 0, high = 0;
    int medium = 0, low = 0;
    List<String> urgent = new ArrayList<>();
    for (Map.Entry<String, Assessment> entry : assessments.entrySet()) {
      Assessment a = entry.getValue();
      switch (a.status()) {
        case OK -> clean++;
        case UNKNOWN -> unknown++;
        case VULNERABLE -> {
          vulnerable++;
          total += a.count();
          critical += a.count(Severity.CRITICAL);
          high += a.count(Severity.HIGH);
          medium += a.count(Severity.MEDIUM);
          low += a.count(Severity.LOW);
          if (a.requiresAction()) urgent.add(entry.getKey() + ": " + a.recommendation());
        }
      }
    }
    return new Tree()
        .with("totalScanned", assessments.size())
        .with("vulnerableDependencies", vulnerable)
        .with("cleanDependencies", clean)
        .with("unknownDependencies", unknown)
        .with("totalVulnerabilities", total)
        .with("criticalCount", critical)
        .with("highCount", high)
        .with("mediumCount", medium)
        .with("lowCount", low)
        .with("actionRequired", !urgent.isEmpty())
        .with("urgentActions", urgent);
  }

  // --- OSV ---

  private List<Object> query(MavenCoordinate c) {
    Optional<List<Object>> cached =
        responses.computeIfAbsent(c.toCoordinateString(), _ -> Optional.of(fetch(c)));
    return cached.orElse(List.of());
  }

  private List<Object> fetch(MavenCoordinate c) {
    Web.Response response = web.postJson(OSV.resolve("query"), queryJson(c));
    if (!response.ok()) throw new IllegalStateException("OSV returned HTTP " + response.status());
    Map<String, Object> body = JsonReader.parseObject(response.body());
    String next = JsonReader.string(body, "next_page_token");
    if (next != null && !next.isBlank()) {
      throw new IllegalStateException("OSV returned an incomplete response");
    }
    List<Object> vulns = JsonReader.array(body, "vulns");
    for (Object v : vulns) {
      String id = JsonReader.string(v, "id");
      if (id == null || id.isBlank()) throw new IllegalStateException("invalid OSV record");
    }
    return vulns;
  }

  /** Coordinates OSV's batch endpoint reports with no records; any failure means no shortcut. */
  private Set<String> prefilterClean(List<MavenCoordinate> coordinates) {
    List<MavenCoordinate> eligible = new ArrayList<>();
    for (MavenCoordinate c : coordinates) {
      if (c.version() == null || c.version().isBlank()) continue;
      try {
        MavenCoordinateParser.validateRepositoryCoordinate(c);
        if (!responses.containsKey(c.toCoordinateString())) eligible.add(c);
      } catch (RuntimeException ignored) {
        // scan() reports the invalid coordinate.
      }
    }
    Set<String> clean = new LinkedHashSet<>();
    try {
      for (int from = 0; from < eligible.size(); from += MAX_BATCH_QUERIES) {
        List<MavenCoordinate> chunk =
            eligible.subList(from, Math.min(eligible.size(), from + MAX_BATCH_QUERIES));
        StringBuilder json = new StringBuilder("{\"queries\":[");
        for (int i = 0; i < chunk.size(); i++) {
          if (i > 0) json.append(',');
          json.append(queryJson(chunk.get(i)));
        }
        json.append("]}");
        Web.Response response = web.postJson(OSV.resolve("querybatch"), json.toString());
        if (!response.ok()) return Set.of();
        List<Object> results = JsonReader.array(JsonReader.parseObject(response.body()), "results");
        if (results.size() != chunk.size()) return Set.of();
        for (int i = 0; i < chunk.size(); i++) {
          Object result = results.get(i);
          String next = JsonReader.string(result, "next_page_token");
          if (JsonReader.array(result, "vulns").isEmpty() && (next == null || next.isBlank())) {
            clean.add(chunk.get(i).toCoordinateString());
            responses.putIfAbsent(chunk.get(i).toCoordinateString(), Optional.of(List.of()));
          }
        }
      }
    } catch (RuntimeException ex) {
      return Set.of();
    }
    return clean;
  }

  private static String queryJson(MavenCoordinate c) {
    return Tree.json(
        new Tree()
            .with(
                "package",
                new Tree()
                    .with("ecosystem", "Maven")
                    .with("name", c.groupId() + ":" + c.artifactId()))
            .with("version", c.version()));
  }

  private static List<Object> active(List<Object> vulns) {
    return vulns.stream().filter(v -> JsonReader.string(v, "withdrawn") == null).toList();
  }

  private static Vulnerability vulnerability(Object osv) {
    double score =
        JsonReader.array(osv, "severity").stream().mapToDouble(Security::score).max().orElse(0);
    Severity severity = Severity.fromCvss(score);
    if (severity == Severity.UNKNOWN) severity = databaseSeverity(osv);
    String summary = JsonReader.string(osv, "summary");
    if (summary == null) summary = JsonReader.string(osv, "details");
    if (summary != null && summary.length() > 300) summary = summary.substring(0, 297) + "...";
    String url =
        JsonReader.array(osv, "references").stream()
            .map(r -> JsonReader.string(r, "url"))
            .filter(Objects::nonNull)
            .findFirst()
            .orElse(null);
    return new Vulnerability(JsonReader.string(osv, "id"), severity, score, summary, url);
  }

  private static double score(Object severity) {
    String type = JsonReader.string(severity, "type");
    String vector = JsonReader.string(severity, "score");
    if (vector == null || !List.of("CVSS_V2", "CVSS_V3", "CVSS_V4").contains(type)) return 0;
    try {
      Cvss cvss = Cvss.fromVector(vector);
      return cvss == null ? 0 : cvss.calculateScore().getBaseScore();
    } catch (RuntimeException ex) {
      return 0;
    }
  }

  /** GitHub advisories carry a severity word when no vector can be scored. */
  private static Severity databaseSeverity(Object osv) {
    String word = JsonReader.string(JsonReader.object(osv, "database_specific"), "severity");
    if (word == null) return Severity.UNKNOWN;
    return switch (word.toUpperCase(java.util.Locale.ROOT)) {
      case "CRITICAL" -> Severity.CRITICAL;
      case "HIGH" -> Severity.HIGH;
      case "MODERATE", "MEDIUM" -> Severity.MEDIUM;
      case "LOW" -> Severity.LOW;
      default -> Severity.UNKNOWN;
    };
  }

  /**
   * The lowest published, compatible version above the current one that OSV reports clean, trying
   * at most three candidates; null when none can be verified.
   */
  private String verifiedFix(MavenCoordinate coordinate, List<Object> vulnerabilities) {
    String name = coordinate.groupId() + ":" + coordinate.artifactId();
    String current = coordinate.version();
    List<List<String>> boundariesPerAdvisory = new ArrayList<>();
    for (Object v : vulnerabilities) {
      Set<String> fixed = new LinkedHashSet<>();
      for (Object affected : JsonReader.array(v, "affected")) {
        Map<String, Object> pkg = JsonReader.object(affected, "package");
        if (!"Maven".equals(JsonReader.string(pkg, "ecosystem"))
            || !name.equals(JsonReader.string(pkg, "name"))) {
          continue;
        }
        for (Object range : JsonReader.array(affected, "ranges")) {
          if (!"ECOSYSTEM".equals(JsonReader.string(range, "type"))) continue;
          for (Object event : JsonReader.array(range, "events")) {
            String f = JsonReader.string(event, "fixed");
            if (f != null && !f.isBlank()) fixed.add(f);
          }
        }
      }
      if (!fixed.isEmpty()) boundariesPerAdvisory.add(List.copyOf(fixed));
    }
    if (boundariesPerAdvisory.isEmpty()) return null;

    String required = null;
    String highest = null;
    for (List<String> boundaries : boundariesPerAdvisory) {
      for (String b : boundaries)
        if (highest == null || VERSIONS.compare(b, highest) > 0) highest = b;
      String relevant =
          boundaries.stream()
              .filter(b -> VERSIONS.compare(b, current) > 0)
              .min(VERSIONS)
              .orElse(null);
      if (relevant != null && (required == null || VERSIONS.compare(relevant, required) > 0)) {
        required = relevant;
      }
    }
    if (required == null) required = highest;

    boolean currentIsStable = VERSIONS.isStableVersion(current);
    List<String> compatible;
    try {
      compatible =
          repository.versions(coordinate).stream()
              .filter(v -> VERSIONS.preservesReleaseVariant(current, v))
              .filter(v -> VERSIONS.compare(v, current) > 0)
              .filter(v -> !currentIsStable || VERSIONS.isStableVersion(v))
              .sorted(VERSIONS)
              .toList();
    } catch (RuntimeException ex) {
      return null;
    }
    if (compatible.isEmpty()) return null;
    Set<String> candidates = new LinkedHashSet<>();
    lowestAtLeast(compatible, required).ifPresent(candidates::add);
    lowestAtLeast(compatible, highest).ifPresent(candidates::add);
    candidates.add(compatible.getLast());

    int verifications = 0;
    for (String candidate : candidates) {
      if (verifications++ >= MAX_FIX_VERIFICATIONS) break;
      try {
        MavenCoordinate target =
            MavenCoordinate.of(coordinate.groupId(), coordinate.artifactId(), candidate);
        MavenCoordinateParser.validateRepositoryCoordinate(target);
        if (active(query(target)).isEmpty()) return candidate;
      } catch (RuntimeException ex) {
        return null;
      }
    }
    return null;
  }

  private static Optional<String> lowestAtLeast(List<String> sorted, String boundary) {
    return sorted.stream().filter(v -> VERSIONS.compare(v, boundary) >= 0).findFirst();
  }

  private static String recommendation(Severity severity, String fixed) {
    return switch (severity) {
      case CRITICAL ->
          fixed != null
              ? "URGENT: Update immediately to " + fixed
              : "URGENT: Critical vulnerability; no verified fixed version available";
      case HIGH ->
          fixed != null
              ? "Update recommended to " + fixed
              : "High severity vulnerability; no verified fixed version available";
      case MEDIUM, LOW ->
          fixed != null
              ? "Consider updating to " + fixed
              : "Minor vulnerability - update when convenient";
      case UNKNOWN -> "Unable to assess severity";
    };
  }
}
