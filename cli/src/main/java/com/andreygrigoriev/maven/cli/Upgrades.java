package com.andreygrigoriev.maven.cli;

import com.andreygrigoriev.maven.model.MavenCoordinate;
import com.andreygrigoriev.maven.pom.EffectiveDependency;
import com.andreygrigoriev.maven.pom.EffectivePomResult;
import com.andreygrigoriev.maven.pom.ManagedAlternative;
import com.andreygrigoriev.maven.pom.ManagedDeclaration;
import com.andreygrigoriev.maven.pom.PluginDeclaration;
import com.andreygrigoriev.maven.pom.PluginDependencyDeclaration;
import com.andreygrigoriev.maven.pom.PropertyOverride;
import com.andreygrigoriev.maven.pom.Source;
import com.andreygrigoriev.maven.version.VersionComparator;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;

/**
 * Upgrade recommendations for a resolved POM: deterministic edits (version element or property) and
 * entries that need review (majors, BOM conflicts, explicit overrides, property pins, relocations
 * and vulnerable versions). Ported from maven-tools-mcp's {@code recommend_pom_upgrades}; the edit
 * kinds, ordering and release cooldown behave the same.
 *
 * @author Andrey Grigoriev
 * @since 0.2.0
 */
final class Upgrades {

  /** Which updates become deterministic actions. */
  enum Mode {
    MINOR_PATCH,
    ALL
  }

  private static final int MAX_LISTED = 10;
  private static final int MAX_TIMESTAMP_LOOKUPS = 5;
  private static final long MILLIS_PER_DAY = 86_400_000L;

  private final MavenRepository repository;
  private final Security security;
  private final Insights insights;
  private final VersionComparator versions = new VersionComparator();

  Upgrades(MavenRepository repository, Security security, Insights insights) {
    this.repository = repository;
    this.security = security;
    this.insights = insights;
  }

  /** Per-run lookup state: failures, misses and the release cooldown. */
  private final class Run {
    final Integer minReleaseAgeDays;
    final long cutoff;
    final Map<String, String> failures = new LinkedHashMap<>();
    final Set<String> notFound = new LinkedHashSet<>();
    final Set<String> cooldownBlocked = new LinkedHashSet<>();
    final Map<String, Boolean> eligibility = new HashMap<>();

    Run(Integer minReleaseAgeDays) {
      this.minReleaseAgeDays =
          minReleaseAgeDays != null && minReleaseAgeDays > 0 ? minReleaseAgeDays : null;
      this.cutoff =
          this.minReleaseAgeDays == null
              ? 0
              : System.currentTimeMillis() - this.minReleaseAgeDays * MILLIS_PER_DAY;
    }

    List<String> lookup(MavenCoordinate coordinate) {
      String key = coordinate.groupId() + ":" + coordinate.artifactId();
      try {
        List<String> found = repository.versions(coordinate);
        if (found.isEmpty()) notFound.add(key);
        return found;
      } catch (RuntimeException ex) {
        failures.putIfAbsent(key, ex.getMessage());
        return List.of();
      }
    }

    String latestStable(MavenCoordinate coordinate) {
      for (String candidate : lookup(coordinate)) {
        if (!versions.isStableVersion(candidate)) continue;
        if (coordinate.version() != null
            && !versions.preservesReleaseVariant(coordinate.version(), candidate)) {
          continue;
        }
        return candidate;
      }
      return null;
    }

    boolean oldEnough(MavenCoordinate coordinate, String version) {
      String key = coordinate.groupId() + ":" + coordinate.artifactId() + ":" + version;
      return eligibility.computeIfAbsent(
          key,
          _ -> {
            try {
              return repository
                  .publishedAt(coordinate, version)
                  .filter(t -> t > 0 && t <= cutoff)
                  .isPresent();
            } catch (RuntimeException ex) {
              failures.putIfAbsent(
                  coordinate.groupId() + ":" + coordinate.artifactId(), ex.getMessage());
              return false;
            }
          });
    }

    List<String> warnings() {
      List<String> out = new ArrayList<>();
      if (!failures.isEmpty()) {
        out.add(
            "Version lookup failed for "
                + failures.size()
                + (failures.size() == 1 ? " coordinate" : " coordinates")
                + ": "
                + listed(failures.keySet()));
      }
      if (!notFound.isEmpty()) {
        out.add("Not found in the configured repository (skipped): " + listed(notFound));
      }
      if (!cooldownBlocked.isEmpty()) {
        out.add(
            "Release cooldown (--min-release-age "
                + minReleaseAgeDays
                + "): no upgrade emitted for "
                + cooldownBlocked.size()
                + (cooldownBlocked.size() == 1 ? " coordinate" : " coordinates")
                + " because newer versions are too recent or have no usable publish time: "
                + listed(cooldownBlocked));
      }
      return out;
    }
  }

  Tree recommend(
      EffectivePomResult resolved, Mode mode, boolean scanSecurity, Integer minReleaseAgeDays) {
    Run run = new Run(minReleaseAgeDays);
    List<Tree> actions = new ArrayList<>();
    List<Tree> attention = new ArrayList<>();
    List<Tree> relocated = relocated(resolved);

    // Only the direct parent and the root's own BOM imports have a version the user can edit.
    Map<String, MavenCoordinate> boms = new LinkedHashMap<>();
    if (!resolved.parentChain().isEmpty()) {
      MavenCoordinate parent = resolved.parentChain().getFirst();
      boms.put(Insights.ga(parent), parent);
    }
    for (MavenCoordinate bom : resolved.rootImportedBoms()) boms.putIfAbsent(Insights.ga(bom), bom);
    for (MavenCoordinate bom : boms.values()) {
      if (bom.version() == null) continue;
      classify(
          run,
          bom,
          bom.version(),
          run.latestStable(bom),
          mode,
          Source.MANAGED.name(),
          bom.toCoordinateString(),
          (target, type) ->
              action("bom_bump", bom.groupId(), bom.artifactId(), bom.version(), target, type),
          actions,
          attention);
    }
    for (ManagedDeclaration d : resolved.rootManagedDeclarations()) {
      MavenCoordinate c = MavenCoordinate.of(d.groupId(), d.artifactId(), d.version());
      classify(
          run,
          c,
          d.version(),
          run.latestStable(c),
          mode,
          "MANAGED_DECLARATION",
          null,
          (target, type) ->
              action("managed_decl_bump", d.groupId(), d.artifactId(), d.version(), target, type)
                  .with("editTarget", d.editTarget())
                  .with("propertyName", d.propertyName()),
          actions,
          attention);
    }
    for (PluginDependencyDeclaration d : resolved.rootPluginDependencyDeclarations()) {
      MavenCoordinate c = MavenCoordinate.of(d.groupId(), d.artifactId(), d.version());
      classify(
          run,
          c,
          d.version(),
          run.latestStable(c),
          mode,
          "PLUGIN_DEPENDENCY",
          null,
          (target, type) ->
              action("plugin_dep_bump", d.groupId(), d.artifactId(), d.version(), target, type)
                  .with("editTarget", d.editTarget())
                  .with("propertyName", d.propertyName())
                  .with("declaredIn", d.declaredIn())
                  .with("ownerGroupId", d.pluginGroupId())
                  .with("ownerArtifactId", d.pluginArtifactId()),
          actions,
          attention);
    }
    Set<String> seenPlugins = new HashSet<>();
    for (PluginDeclaration d : resolved.rootPluginDeclarations()) {
      boolean property = ManagedDeclaration.EDIT_TARGET_PROPERTY.equals(d.editTarget());
      String key =
          String.join(
              "|",
              d.groupId(),
              d.artifactId(),
              d.version(),
              d.editTarget(),
              property ? d.propertyName() : d.declaredIn());
      if (!seenPlugins.add(key)) continue;
      MavenCoordinate c = MavenCoordinate.of(d.groupId(), d.artifactId(), d.version());
      classify(
          run,
          c,
          d.version(),
          run.latestStable(c),
          mode,
          "PLUGIN",
          null,
          (target, type) ->
              action("plugin_bump", d.groupId(), d.artifactId(), d.version(), target, type)
                  .with("editTarget", d.editTarget())
                  .with("propertyName", d.propertyName())
                  .with("declaredIn", d.declaredIn()),
          actions,
          attention);
    }
    for (EffectiveDependency dep : resolved.dependencies()) {
      classifyDependency(run, dep, mode, actions, attention);
    }
    for (PropertyOverride override : resolved.propertyOverrides()) {
      Tree entry = propertyOverride(run, override);
      if (entry != null) attention.add(entry);
    }

    List<String> warnings = new ArrayList<>(resolved.warnings());
    for (EffectiveDependency dep : resolved.dependencies()) {
      if (!dep.directlyEditable() && dep.source() == Source.EXPLICIT) {
        warnings.add(
            "Dependency "
                + dep.groupId()
                + ":"
                + dep.artifactId()
                + " requires a manual profile, inherited-property or artifact-variant edit");
      }
    }
    Tree result = new Tree();
    if (!scanSecurity) {
      warnings.addAll(run.warnings());
      List<Tree> needs = new ArrayList<>(relocated);
      needs.addAll(attention);
      return result
          .with("deterministicActions", actions)
          .with("needsAttention", needs)
          .with("warnings", warnings)
          .with("incomplete", run.failures.isEmpty() ? null : true);
    }
    SecurityOutcome outcome = applySecurity(run, resolved, actions);
    int unknown = (int) outcome.summary().get("unknown");
    if (unknown > 0) warnings.add("Security scan unavailable for " + unknown + " dependencies");
    warnings.addAll(run.warnings());
    List<Tree> needs = new ArrayList<>(outcome.vulnerable());
    needs.addAll(relocated);
    needs.addAll(attention);
    return result
        .with("deterministicActions", outcome.actions())
        .with("needsAttention", needs)
        .with("securitySummary", outcome.summary())
        .with("warnings", warnings)
        .with("incomplete", run.failures.isEmpty() ? null : true);
  }

  private static Tree action(
      String kind, String groupId, String artifactId, String current, String target, String type) {
    return new Tree()
        .with("kind", kind)
        .with("groupId", groupId)
        .with("artifactId", artifactId)
        .with("current", current)
        .with("target", target)
        .with("updateType", type);
  }

  private void classifyDependency(
      Run run, EffectiveDependency dep, Mode mode, List<Tree> actions, List<Tree> attention) {
    if (dep.source() == Source.MANAGED && dep.conflicts().isEmpty()) return;
    MavenCoordinate c = MavenCoordinate.of(dep.groupId(), dep.artifactId(), dep.effectiveVersion());
    String latest = run.latestStable(c);
    if (!dep.conflicts().isEmpty() && dep.source() != Source.EXPLICIT_OVERRIDE) {
      attention.add(
          new Tree()
              .with("kind", "conflict")
              .with("groupId", dep.groupId())
              .with("artifactId", dep.artifactId())
              .with("currentlyResolvesTo", dep.effectiveVersion())
              .with(
                  "currentlyManagedBy",
                  dep.managedBy().map(MavenCoordinate::toCoordinateString).orElse(null))
              .with("candidates", candidates(dep, true))
              .with("latestOnCentral", latest));
      return;
    }
    if (dep.source() == Source.EXPLICIT_OVERRIDE) {
      attention.add(
          new Tree()
              .with("kind", "explicit_override")
              .with("groupId", dep.groupId())
              .with("artifactId", dep.artifactId())
              .with("currentExplicit", dep.effectiveVersion())
              .with("managingCandidates", candidates(dep, false))
              .with("latestOnCentral", latest));
      return;
    }
    if (!dep.directlyEditable()) return;
    classify(
        run,
        c,
        dep.effectiveVersion(),
        latest,
        mode,
        Source.EXPLICIT.name(),
        null,
        (target, type) ->
            action(
                "explicit_bump",
                dep.groupId(),
                dep.artifactId(),
                dep.effectiveVersion(),
                target,
                type),
        actions,
        attention);
  }

  /**
   * A minor or patch upgrade becomes an action. In MINOR_PATCH mode a major upgrade becomes a
   * {@code major_available} entry plus, when a newer same-major version exists, an action for that;
   * ALL mode makes the major itself an action. A release cooldown may pick an older target.
   */
  private void classify(
      Run run,
      MavenCoordinate coordinate,
      String current,
      String latest,
      Mode mode,
      String majorSource,
      String majorManagedBy,
      BiFunction<String, String, Tree> factory,
      List<Tree> actions,
      List<Tree> attention) {
    if (latest == null || versions.compare(current, latest) >= 0) return;
    String type = versions.determineUpdateType(current, latest);
    boolean minorPatchOnly = mode == Mode.MINOR_PATCH;
    if (Insights.MAJOR.equals(type) && minorPatchOnly) {
      String sameMajor = currentMajorLatest(run, coordinate, current);
      Tree major =
          new Tree()
              .with("kind", "major_available")
              .with("groupId", coordinate.groupId())
              .with("artifactId", coordinate.artifactId())
              .with("current", current)
              .with("currentMajorLatest", sameMajor != null ? sameMajor : current)
              .with("latestStable", latest)
              .with("source", majorSource)
              .with("managedByCoordinate", majorManagedBy);
      if (!attention.contains(major)) attention.add(major);
      if (sameMajor != null && versions.compare(current, sameMajor) < 0) {
        String sameType = versions.determineUpdateType(current, sameMajor);
        if (Insights.MINOR.equals(sameType) || Insights.PATCH.equals(sameType)) {
          add(run, coordinate, current, sameMajor, sameType, true, factory, actions);
        }
      }
    } else if (List.of(Insights.MAJOR, Insights.MINOR, Insights.PATCH).contains(type)) {
      add(run, coordinate, current, latest, type, minorPatchOnly, factory, actions);
    }
  }

  private void add(
      Run run,
      MavenCoordinate coordinate,
      String current,
      String preferred,
      String preferredType,
      boolean minorPatchOnly,
      BiFunction<String, String, Tree> factory,
      List<Tree> actions) {
    if (run.minReleaseAgeDays == null) {
      actions.add(factory.apply(preferred, preferredType));
      return;
    }
    List<String> candidates = new ArrayList<>();
    candidates.add(preferred);
    run.lookup(coordinate).stream()
        .filter(versions::isStableVersion)
        .filter(v -> versions.preservesReleaseVariant(current, v))
        .filter(v -> versions.compare(current, v) < 0)
        .filter(v -> versions.compare(v, preferred) < 0)
        .filter(
            v -> {
              String t = versions.determineUpdateType(current, v);
              return Insights.MINOR.equals(t)
                  || Insights.PATCH.equals(t)
                  || (!minorPatchOnly && Insights.MAJOR.equals(t));
            })
        .sorted(versions.reversed())
        .limit(MAX_TIMESTAMP_LOOKUPS - 1L)
        .forEach(candidates::add);
    for (String candidate : candidates) {
      if (!run.oldEnough(coordinate, candidate)) continue;
      if (candidate.equals(preferred)) {
        actions.add(factory.apply(preferred, preferredType));
      } else {
        actions.add(
            factory
                .apply(candidate, versions.determineUpdateType(current, candidate))
                .with("heldBackFrom", preferred));
      }
      return;
    }
    run.cooldownBlocked.add(coordinate.groupId() + ":" + coordinate.artifactId() + ":" + preferred);
  }

  private String currentMajorLatest(Run run, MavenCoordinate coordinate, String current) {
    int[] parts = versions.parseVersion(current).numericParts();
    if (parts.length == 0) return null;
    int major = parts[0];
    for (String candidate : run.lookup(coordinate)) {
      int[] candidateParts = versions.parseVersion(candidate).numericParts();
      if (versions.isStableVersion(candidate)
          && versions.preservesReleaseVariant(current, candidate)
          && candidateParts.length > 0
          && candidateParts[0] == major
          && versions.compare(current, candidate) <= 0) {
        return candidate;
      }
    }
    return null;
  }

  private static List<Tree> candidates(EffectiveDependency dep, boolean includeWinner) {
    List<Tree> out = new ArrayList<>();
    if (includeWinner) {
      dep.managedBy()
          .ifPresent(
              bom ->
                  out.add(
                      new Tree()
                          .with("version", dep.effectiveVersion())
                          .with("managedByCoordinate", bom.toCoordinateString())));
    }
    for (ManagedAlternative alt : dep.conflicts()) {
      out.add(
          new Tree()
              .with("version", alt.version())
              .with("managedByCoordinate", alt.managedBy().toCoordinateString()));
    }
    return out;
  }

  private Tree propertyOverride(Run run, PropertyOverride override) {
    if (override.affects().isEmpty()) return null;
    String[] first = override.affects().getFirst().split(":", 2);
    String pinned = override.pinnedValue();
    String inherited = override.inheritedValue();
    String relation = "unknown";
    if (pinned != null && inherited != null && !pinned.contains("${")) {
      int comparison = versions.compare(pinned, inherited);
      relation =
          comparison < 0
              ? "behind_inherited"
              : comparison > 0 ? "ahead_of_inherited" : "equal_to_inherited";
    }
    String latest =
        run.latestStable(
            MavenCoordinate.of(
                first[0], first[1], pinned != null && !pinned.contains("${") ? pinned : null));
    return new Tree()
        .with("kind", "property_override")
        .with("groupId", first[0])
        .with("artifactId", first.length > 1 ? first[1] : null)
        .with("propertyName", override.propertyName())
        .with("pinnedValue", pinned)
        .with("inheritedValue", inherited)
        .with("definedIn", override.definedIn())
        .with("affects", override.affects())
        .with("affectedCount", override.affectedCount())
        .with("relation", relation)
        .with("latestOnCentral", latest);
  }

  /** Relocations of what the POM declares itself (explicit dependencies and managed entries). */
  private List<Tree> relocated(EffectivePomResult resolved) {
    record Declared(String groupId, String artifactId, String current, String source) {}
    Set<Declared> declared = new LinkedHashSet<>();
    for (EffectiveDependency dep : resolved.dependencies()) {
      if (dep.source() == Source.EXPLICIT || dep.source() == Source.EXPLICIT_OVERRIDE) {
        declared.add(
            new Declared(
                dep.groupId(), dep.artifactId(), dep.effectiveVersion(), dep.source().name()));
      }
    }
    for (ManagedDeclaration d : resolved.rootManagedDeclarations()) {
      declared.add(new Declared(d.groupId(), d.artifactId(), d.version(), "MANAGED_DECLARATION"));
    }
    List<String> distinct =
        declared.stream().map(d -> d.groupId() + ":" + d.artifactId()).distinct().toList();
    List<Tree> found =
        Batch.map(
            distinct,
            ga -> {
              String[] parts = ga.split(":", 2);
              return insights.relocation(MavenCoordinate.of(parts[0], parts[1]));
            },
            _ -> null);
    Map<String, Tree> byGa = new HashMap<>();
    for (int i = 0; i < distinct.size(); i++)
      if (found.get(i) != null) byGa.put(distinct.get(i), found.get(i));
    List<Tree> out = new ArrayList<>();
    for (Declared d : declared) {
      Tree info = byGa.get(d.groupId() + ":" + d.artifactId());
      if (info == null) continue;
      out.add(
          new Tree()
              .with("kind", "relocated")
              .with("groupId", d.groupId())
              .with("artifactId", d.artifactId())
              .with("current", d.current())
              .with("source", d.source())
              .with("relocatedTo", info.get("coordinate"))
              .with("relocatedToLatest", info.get("latestVersion"))
              .with("message", info.get("message")));
    }
    return out;
  }

  private record SecurityOutcome(List<Tree> actions, List<Tree> vulnerable, Tree summary) {}

  private SecurityOutcome applySecurity(Run run, EffectivePomResult resolved, List<Tree> actions) {
    Map<String, MavenCoordinate> toScan = new LinkedHashMap<>();
    for (EffectiveDependency dep : resolved.dependencies()) {
      MavenCoordinate c =
          MavenCoordinate.of(dep.groupId(), dep.artifactId(), dep.effectiveVersion());
      toScan.putIfAbsent(c.toCoordinateString(), c);
    }
    Map<String, Security.Assessment> assessments = safeScan(List.copyOf(toScan.values()));
    int vulnerable = 0, clean = 0, unknown = 0;
    Security.Severity worst = null;
    for (String key : toScan.keySet()) {
      Security.Assessment a = assessments.get(key);
      Security.Status status = a == null ? Security.Status.UNKNOWN : a.status();
      if (status == Security.Status.VULNERABLE) {
        vulnerable++;
        Security.Severity severity =
            a.maxSeverity() == null ? Security.Severity.UNKNOWN : a.maxSeverity();
        if (worst == null || severity.ordinal() < worst.ordinal()) worst = severity;
      } else if (status == Security.Status.OK) {
        clean++;
      } else {
        unknown++;
      }
    }
    Tree summary =
        new Tree()
            .with("scanned", toScan.size())
            .with("vulnerable", vulnerable)
            .with("clean", clean)
            .with("unknown", unknown)
            .with("worstSeverity", worst);

    // Second scan: the targets of actions whose current version is vulnerable.
    Map<String, MavenCoordinate> targets = new LinkedHashMap<>();
    for (Tree action : actions) {
      if (!scanned(action)) continue;
      if (status(assessments.get(currentKey(action))) == Security.Status.VULNERABLE) {
        MavenCoordinate t =
            MavenCoordinate.of(
                (String) action.get("groupId"),
                (String) action.get("artifactId"),
                (String) action.get("target"));
        targets.putIfAbsent(t.toCoordinateString(), t);
      }
    }
    Map<String, Security.Assessment> targetAssessments =
        targets.isEmpty() ? Map.of() : safeScan(List.copyOf(targets.values()));
    for (Tree action : actions) {
      Security.Assessment current = assessments.get(currentKey(action));
      if (!scanned(action) || status(current) != Security.Status.VULNERABLE) continue;
      String targetKey =
          action.get("groupId") + ":" + action.get("artifactId") + ":" + action.get("target");
      List<String> severe = new ArrayList<>(current.ids(Security.Severity.CRITICAL));
      severe.addAll(current.ids(Security.Severity.HIGH));
      action.with(
          "security",
          new Tree()
              .with("maxSeverity", current.maxSeverity())
              .with("vulnerabilityCount", current.count())
              .with("vulnerabilityIds", severe)
              .with("targetStatus", status(targetAssessments.get(targetKey))));
    }

    List<Tree> vulnerableEntries = new ArrayList<>();
    Set<String> seen = new HashSet<>();
    for (EffectiveDependency dep : resolved.dependencies()) {
      String key = dep.groupId() + ":" + dep.artifactId() + ":" + dep.effectiveVersion();
      Security.Assessment a = assessments.get(key);
      if (status(a) != Security.Status.VULNERABLE
          || !seen.add(key + "|" + dep.source())
          || fixedByAction(dep, actions)) {
        continue;
      }
      vulnerableEntries.add(
          new Tree()
              .with("kind", "vulnerable")
              .with("groupId", dep.groupId())
              .with("artifactId", dep.artifactId())
              .with("current", dep.effectiveVersion())
              .with("source", dep.source().name())
              .with(
                  "managedByCoordinate",
                  dep.managedBy().map(MavenCoordinate::toCoordinateString).orElse(null))
              .with(
                  "maxSeverity",
                  a.maxSeverity() == null ? Security.Severity.UNKNOWN : a.maxSeverity())
              .with("vulnerabilityCount", a.count())
              .with("criticalIds", a.ids(Security.Severity.CRITICAL))
              .with("highIds", a.ids(Security.Severity.HIGH))
              .with("fixedInVersion", a.fixedInVersion())
              .with(
                  "latestOnCentral",
                  run.latestStable(
                      MavenCoordinate.of(
                          dep.groupId(), dep.artifactId(), dep.effectiveVersion()))));
    }
    vulnerableEntries.sort(
        Comparator.comparingInt((Tree v) -> ((Security.Severity) v.get("maxSeverity")).ordinal())
            .thenComparing(v -> -(int) v.get("vulnerabilityCount"))
            .thenComparing(v -> v.get("groupId") + ":" + v.get("artifactId")));
    return new SecurityOutcome(actions, vulnerableEntries, summary);
  }

  private Map<String, Security.Assessment> safeScan(List<MavenCoordinate> coordinates) {
    try {
      return security.scanAll(coordinates);
    } catch (RuntimeException ex) {
      return Map.of();
    }
  }

  private static Security.Status status(Security.Assessment a) {
    return a == null || a.status() == null ? Security.Status.UNKNOWN : a.status();
  }

  /** A plugin's own version is not a scanned project dependency. */
  private static boolean scanned(Tree action) {
    return !"plugin_bump".equals(action.get("kind"));
  }

  private static String currentKey(Tree action) {
    return action.get("groupId") + ":" + action.get("artifactId") + ":" + action.get("current");
  }

  private static boolean fixedByAction(EffectiveDependency dep, List<Tree> actions) {
    for (Tree action : actions) {
      Object sec = action.get("security");
      if (sec instanceof Tree s
          && !"plugin_dep_bump".equals(action.get("kind"))
          && s.get("targetStatus") == Security.Status.OK
          && dep.groupId().equals(action.get("groupId"))
          && dep.artifactId().equals(action.get("artifactId"))
          && dep.effectiveVersion().equals(action.get("current"))) {
        return true;
      }
    }
    return false;
  }

  private static String listed(Set<String> values) {
    List<String> all = List.copyOf(values);
    String head = String.join(", ", all.subList(0, Math.min(all.size(), MAX_LISTED)));
    return all.size() > MAX_LISTED ? head + " and " + (all.size() - MAX_LISTED) + " more" : head;
  }
}
