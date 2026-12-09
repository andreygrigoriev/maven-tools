package com.andreygrigoriev.maven.pom.custom;

import com.andreygrigoriev.maven.model.MavenCoordinate;
import com.andreygrigoriev.maven.pom.ManagedDependency;
import com.andreygrigoriev.maven.pom.ManagementKey;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * BOM imports and management injection for an interpolated, inheritance-assembled model, mirroring
 * the second phase of Maven's model builder.
 *
 * <p>Imports are processed in management order, each BOM built as its own effective model; their
 * entries only fill keys that direct and inherited management (and earlier imports) left open. Then
 * dependencies without a version take the first managed version for their key.
 *
 * @author Andrey Grigoriev
 * @since 3.4.0
 */
final class ManagementAssembler {

  private ManagementAssembler() {}

  /** Effective management after imports, and the candidates it was arbitrated from. */
  record Management(List<WorkingDependency> entries, List<ManagedDependency> candidates) {}

  /**
   * Resolves the model's BOM imports.
   *
   * @param model the interpolated model
   * @param importing the import chain ({@code g:a:v} of every model currently importing)
   * @param buildImport builds an imported BOM's effective management; receives its coordinate
   */
  static Management importManagement(
      WorkingModel model,
      Collection<String> importing,
      ResolutionSession session,
      Function<MavenCoordinate, List<ManagedDependency>> buildImport) {
    List<WorkingDependency> entries = new ArrayList<>(model.management);
    if (entries.isEmpty()) return new Management(entries, List.of());
    String self = model.groupId + ":" + model.artifactId + ":" + model.version;
    boolean added = importing.add(self);
    List<List<ManagedDependency>> imported = new ArrayList<>();
    try {
      for (Iterator<WorkingDependency> it = entries.iterator(); it.hasNext(); ) {
        WorkingDependency entry = it.next();
        if (!entry.isBomImport()) continue;
        it.remove();
        List<ManagedDependency> management = loadImport(entry, importing, session, buildImport);
        if (management != null) imported.add(management);
      }
    } finally {
      if (added) importing.remove(self);
    }
    List<ManagedDependency> candidates = new ArrayList<>();
    entries.forEach(entry -> candidates.add(entry.toManaged()));
    imported.forEach(candidates::addAll);
    if (imported.isEmpty()) return new Management(entries, candidates);

    Map<ManagementKey, WorkingDependency> merged = new LinkedHashMap<>();
    for (WorkingDependency entry : entries) merged.put(entry.key(), entry);
    for (List<ManagedDependency> management : imported) {
      for (ManagedDependency entry : management) {
        if (!merged.containsKey(entry.key())) {
          merged.put(entry.key(), WorkingDependency.managed(entry));
        }
      }
    }
    List<WorkingDependency> result = new ArrayList<>(merged.values());
    return new Management(result, candidates);
  }

  private static List<ManagedDependency> loadImport(
      WorkingDependency entry,
      Collection<String> importing,
      ResolutionSession session,
      Function<MavenCoordinate, List<ManagedDependency>> buildImport) {
    String missing =
        isBlank(entry.groupId())
            ? "groupId"
            : isBlank(entry.artifactId())
                ? "artifactId"
                : isBlank(entry.version()) ? "version" : null;
    if (missing != null) {
      session.error(
          "'dependencyManagement.dependencies.dependency."
              + missing
              + "' for "
              + entry.key().display()
              + ":pom is missing; the import was skipped");
      return null;
    }
    String coordinate = entry.groupId() + ":" + entry.artifactId() + ":" + entry.version();
    if (importing.contains(coordinate)) {
      session.error(
          "The dependencies of type=pom and with scope=import form a cycle: "
              + String.join(" -> ", importing)
              + " -> "
              + coordinate);
      return null;
    }
    List<ManagedDependency> cached = session.importedManagement(coordinate);
    if (cached != null) return cached;
    int errorsBefore = session.errors();
    List<ManagedDependency> management =
        buildImport.apply(MavenCoordinate.of(entry.groupId(), entry.artifactId(), entry.version()));
    if (session.errors() != errorsBefore) {
      // Maven fails the import's model build; the import then contributes nothing.
      return null;
    }
    session.rememberImportedManagement(coordinate, management);
    return management;
  }

  /**
   * Injects managed versions into dependencies that declare none. Maven applies the first entry
   * with a version for each key.
   */
  static void injectManagement(
      List<WorkingDependency> dependencies, List<WorkingDependency> management) {
    Map<ManagementKey, WorkingDependency> byKey = new HashMap<>();
    for (WorkingDependency dependency : dependencies) byKey.put(dependency.key(), dependency);
    for (WorkingDependency managed : management) {
      WorkingDependency dependency = byKey.get(managed.key());
      if (dependency != null && dependency.version() == null && managed.version() != null) {
        dependency.injectVersion(managed.version());
      }
    }
  }

  private static boolean isBlank(String value) {
    return value == null || value.isBlank();
  }
}
