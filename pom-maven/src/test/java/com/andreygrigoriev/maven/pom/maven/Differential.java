package com.andreygrigoriev.maven.pom.maven;

import com.andreygrigoriev.maven.pom.EffectiveModel;
import com.andreygrigoriev.maven.pom.EffectivePomResult;
import com.andreygrigoriev.maven.pom.ModelEngine;
import com.andreygrigoriev.maven.pom.PomFetcher;
import com.andreygrigoriev.maven.pom.PomResolver;
import com.andreygrigoriev.maven.pom.custom.CustomModelEngine;
import com.andreygrigoriev.maven.pom.raw.RawModel;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Differential harness: resolves one POM with the Apache Maven model builder (the oracle) and with
 * the custom engine, and lists every observable difference.
 *
 * <p>Compared: the full {@link EffectivePomResult} except warning texts (effective version, source
 * classification, managing POM, losing candidates and edit targets of every declaration, parent
 * chain, imports, property overrides), and the engine-level {@link EffectiveModel} (effective
 * properties, dependency versions, management after imports with provenance, candidates, active
 * profiles, ancestors). Warnings are compared by presence only: their texts come from different
 * implementations, but a result must never look complete on one side and partial on the other.
 */
final class Differential {

  private Differential() {}

  /** One engine's outcome: a result and the model it came from, or the exception it threw. */
  record Outcome(EffectivePomResult result, EffectiveModel model, RuntimeException failure) {

    @Override
    public String toString() {
      if (failure != null) return "failed: " + failure;
      return "dependencies="
          + result.dependencies()
          + "\nwarnings="
          + result.warnings()
          + "\nmanagement="
          + model.dependencyManagement()
          + "\nversions="
          + new TreeMap<>(
              model.dependencyVersions().entrySet().stream()
                  .collect(
                      java.util.stream.Collectors.toMap(
                          e -> e.getKey().toString(), java.util.Map.Entry::getValue)));
    }
  }

  static Outcome maven(String root, PomFetcher fetcher) {
    return run(new MavenModelEngine(), root, fetcher);
  }

  static Outcome custom(String root, PomFetcher fetcher) {
    return run(new CustomModelEngine(), root, fetcher);
  }

  static Outcome run(ModelEngine engine, String root, PomFetcher fetcher) {
    EffectiveModel[] captured = new EffectiveModel[1];
    ModelEngine capturing =
        (xml, f, warnings) -> {
          captured[0] = engine.build(xml, f, warnings);
          return captured[0];
        };
    try {
      EffectivePomResult result = new PomResolver(capturing, fetcher).resolve(root);
      return new Outcome(result, captured[0], null);
    } catch (RuntimeException ex) {
      return new Outcome(null, captured[0], ex);
    }
  }

  /** Lists the differences between the oracle's and the custom engine's outcomes. */
  static List<String> compare(Outcome maven, Outcome custom) {
    List<String> differences = new ArrayList<>();
    if (maven.failure() != null || custom.failure() != null) {
      if (maven.failure() == null || custom.failure() == null) {
        differences.add("failure: maven=" + maven.failure() + " custom=" + custom.failure());
      } else if (!maven.failure().getClass().equals(custom.failure().getClass())) {
        differences.add(
            "failure type: maven="
                + maven.failure().getClass().getSimpleName()
                + " custom="
                + custom.failure().getClass().getSimpleName());
      }
      return differences;
    }
    EffectivePomResult m = maven.result();
    EffectivePomResult c = custom.result();
    check(differences, "dependencies", m.dependencies(), c.dependencies());
    check(differences, "parentChain", m.parentChain(), c.parentChain());
    check(differences, "rootImportedBoms", m.rootImportedBoms(), c.rootImportedBoms());
    check(
        differences,
        "rootManagedDeclarations",
        m.rootManagedDeclarations(),
        c.rootManagedDeclarations());
    check(
        differences,
        "rootPluginDependencyDeclarations",
        m.rootPluginDependencyDeclarations(),
        c.rootPluginDependencyDeclarations());
    check(
        differences,
        "rootPluginDeclarations",
        m.rootPluginDeclarations(),
        c.rootPluginDeclarations());
    check(differences, "propertyOverrides", m.propertyOverrides(), c.propertyOverrides());
    check(
        differences,
        "warnings present",
        !m.warnings().isEmpty() + " " + m.warnings(),
        !c.warnings().isEmpty() + " " + c.warnings(),
        !m.warnings().isEmpty() == !c.warnings().isEmpty());

    EffectiveModel mm = maven.model();
    EffectiveModel cm = custom.model();
    check(differences, "model.project", mm.project(), cm.project());
    check(differences, "model.parent", mm.parent(), cm.parent());
    checkMap(differences, "model.properties", mm.properties(), cm.properties());
    check(
        differences, "model.dependencyVersions", mm.dependencyVersions(), cm.dependencyVersions());
    check(
        differences,
        "model.dependencyManagement",
        mm.dependencyManagement(),
        cm.dependencyManagement());
    check(
        differences,
        "model.managementCandidates",
        mm.managementCandidates(),
        cm.managementCandidates());
    check(
        differences, "model.activeRootProfiles", mm.activeRootProfiles(), cm.activeRootProfiles());
    check(
        differences,
        "model.ancestors",
        mm.ancestors().stream().map(RawModel::coordinate).toList(),
        cm.ancestors().stream().map(RawModel::coordinate).toList());
    return differences;
  }

  /** Compares maps key by key, so large property maps report only what differs. */
  private static void checkMap(
      List<String> differences,
      String what,
      Map<String, String> maven,
      Map<String, String> custom) {
    TreeSet<String> keys = new TreeSet<>(maven.keySet());
    keys.addAll(custom.keySet());
    for (String key : keys) {
      check(differences, what + "[" + key + "]", maven.get(key), custom.get(key));
    }
  }

  private static void check(List<String> differences, String what, Object maven, Object custom) {
    check(differences, what, maven, custom, Objects.equals(maven, custom));
  }

  private static void check(
      List<String> differences, String what, Object maven, Object custom, boolean equal) {
    if (!equal) {
      differences.add(what + ":\n    maven : " + maven + "\n    custom: " + custom);
    }
  }
}
