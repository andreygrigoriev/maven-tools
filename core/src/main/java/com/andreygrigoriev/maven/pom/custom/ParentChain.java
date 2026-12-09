package com.andreygrigoriev.maven.pom.custom;

import com.andreygrigoriev.maven.model.MavenCoordinate;
import com.andreygrigoriev.maven.pom.ManagementKey;
import com.andreygrigoriev.maven.pom.raw.RawDependency;
import com.andreygrigoriev.maven.pom.raw.RawModel;
import com.andreygrigoriev.maven.pom.raw.RawParent;
import com.andreygrigoriev.maven.pom.raw.RawProfile;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Walks a model's {@code <parent>} chain by coordinates and assembles inheritance, mirroring the
 * first phase of Maven's model builder.
 *
 * <p>Per lineage member, in order: duplicate dependencies are merged (last wins), {@code
 * activeByDefault} profiles are injected (profile wins), then the next parent is loaded. After the
 * walk, inheritance is assembled from the top down with the child winning. Nothing is interpolated
 * here: Maven interpolates the assembled model once, so a parent's {@code ${project.version}} binds
 * to the model being built.
 *
 * @author Andrey Grigoriev
 * @since 3.4.0
 */
final class ParentChain {

  private ParentChain() {}

  /** The assembled model and the raw ancestors that contributed to it, closest first. */
  record Assembled(WorkingModel model, List<RawModel> ancestors) {}

  static Assembled assemble(RawModel root, ResolutionSession session) {
    List<WorkingModel> lineage = new ArrayList<>();
    Set<String> ids = new LinkedHashSet<>();
    ids.add(String.valueOf(root.coordinate().toCoordinateString()));
    RawModel current = root;
    while (true) {
      session.checkDeadline();
      lineage.add(prepare(current));
      RawParent parent = current.parent();
      if (parent == null) break;
      MavenCoordinate coordinate =
          MavenCoordinate.of(parent.groupId(), parent.artifactId(), parent.version());
      String id = coordinate.toCoordinateString();
      if (!ids.add(id)) {
        session.error("The parents form a cycle: " + String.join(" -> ", ids) + " -> " + id);
        break;
      }
      current = session.load(coordinate);
    }
    inheritSuperPom(lineage.getLast());
    for (int i = lineage.size() - 2; i >= 0; i--) {
      inherit(lineage.get(i), lineage.get(i + 1));
    }
    List<RawModel> ancestors =
        lineage.subList(1, lineage.size()).stream().map(model -> model.raw).toList();
    return new Assembled(lineage.getFirst(), ancestors);
  }

  /** Normalizes one lineage member and injects its default-active profiles. */
  private static WorkingModel prepare(RawModel raw) {
    WorkingModel model = new WorkingModel(raw);
    model.dependencies = merge(List.of(), model.dependencies, true);
    MavenCoordinate source = raw.coordinate();
    for (RawProfile profile : raw.profiles()) {
      // With host activators never evaluated, no profile is activated explicitly, so Maven's rule
      // reduces to: every activeByDefault profile applies.
      if (!profile.activeByDefault()) continue;
      model.activeProfiles.add(profile.id());
      model.properties.putAll(profile.properties());
      model.dependencies = merge(model.dependencies, wrap(profile.dependencies(), source), true);
      model.management =
          merge(model.management, wrap(profile.dependencyManagement(), source), true);
    }
    return model;
  }

  /**
   * The properties of Maven's built-in super POM ({@code pom-4.0.0.xml} of the Maven version the
   * differential tests pin), which every lineage ends with. It has no dependency management.
   */
  static final Map<String, String> SUPER_POM_PROPERTIES =
      Map.of(
          "project.build.sourceEncoding", "UTF-8",
          "project.reporting.outputEncoding", "UTF-8",
          "project.build.outputTimestamp", "1980-02-01T00:00:00Z");

  private static void inheritSuperPom(WorkingModel top) {
    Map<String, String> properties = new LinkedHashMap<>(SUPER_POM_PROPERTIES);
    properties.putAll(top.properties);
    top.properties = properties;
  }

  /**
   * Child-wins inheritance of the fields the resolver uses. {@code artifactId}, {@code packaging},
   * {@code name} and profiles are not inherited, as in Maven.
   */
  private static void inherit(WorkingModel child, WorkingModel parent) {
    if (child.groupId == null) child.groupId = parent.groupId;
    if (child.version == null) child.version = parent.version;
    if (child.description == null) child.description = parent.description;
    if (child.url == null && parent.url != null && child.artifactId != null) {
      child.url =
          parent.url.endsWith("/")
              ? parent.url + child.artifactId
              : parent.url + "/" + child.artifactId;
    }
    Map<String, String> properties = new LinkedHashMap<>(parent.properties);
    properties.putAll(child.properties);
    child.properties = properties;
    child.dependencies = merge(child.dependencies, parent.dependencies, false);
    child.management = merge(child.management, parent.management, false);
  }

  /**
   * Merges keyed lists as Maven's model merger does: target entries keep their positions (later
   * duplicates replace earlier ones), new source entries are appended, and on a key collision the
   * source entry replaces the target entry only when the source is dominant.
   */
  static List<WorkingDependency> merge(
      List<WorkingDependency> target, List<WorkingDependency> source, boolean sourceDominant) {
    if (source.isEmpty()) return target;
    Map<ManagementKey, WorkingDependency> merged = new LinkedHashMap<>();
    for (WorkingDependency dependency : target) merged.put(dependency.key(), dependency);
    for (WorkingDependency dependency : source) {
      if (sourceDominant) {
        merged.put(dependency.key(), dependency);
      } else {
        merged.putIfAbsent(dependency.key(), dependency);
      }
    }
    return new ArrayList<>(merged.values());
  }

  private static List<WorkingDependency> wrap(
      List<RawDependency> dependencies, MavenCoordinate source) {
    return dependencies.stream().map(d -> WorkingDependency.of(d, source)).toList();
  }
}
