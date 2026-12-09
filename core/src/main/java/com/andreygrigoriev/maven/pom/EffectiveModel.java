package com.andreygrigoriev.maven.pom;

import com.andreygrigoriev.maven.model.MavenCoordinate;
import com.andreygrigoriev.maven.pom.raw.RawModel;
import com.andreygrigoriev.maven.pom.raw.RawParent;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * What a {@link ModelEngine} computes for the root POM: the parts of Maven's effective model that
 * {@link EffectivePomResult} is derived from. Both engines produce this, so the result-building
 * code is shared and the differential tests compare engine semantics only.
 *
 * @param project the effective coordinate of the root (inherited groupId / version applied,
 *     interpolated)
 * @param parent the root's {@code <parent>} element, interpolated; null when it has none
 * @param properties effective, interpolated properties (inheritance and active profiles applied)
 * @param dependencyVersions effective version of every effective dependency after management
 *     injection, by key; dependencies without a version are absent
 * @param dependencyManagement effective management after BOM imports, in Maven's order
 * @param managementCandidates direct and inherited management followed by every imported BOM's
 *     entries, before arbitration; the source of losing candidates
 * @param activeRootProfiles ids of the root POM's own profiles that were applied
 * @param ancestors raw parent models, closest first (placeholders for unfetchable parents)
 * @author Andrey Grigoriev
 * @since 3.4.0
 */
public record EffectiveModel(
    MavenCoordinate project,
    RawParent parent,
    Map<String, String> properties,
    Map<ManagementKey, String> dependencyVersions,
    List<ManagedDependency> dependencyManagement,
    List<ManagedDependency> managementCandidates,
    Set<String> activeRootProfiles,
    List<RawModel> ancestors) {

  public EffectiveModel {
    Objects.requireNonNull(project, "project must not be null");
    properties = Map.copyOf(properties);
    dependencyVersions = Map.copyOf(dependencyVersions);
    dependencyManagement = List.copyOf(dependencyManagement);
    managementCandidates = List.copyOf(managementCandidates);
    activeRootProfiles = Set.copyOf(activeRootProfiles);
    ancestors = List.copyOf(ancestors);
  }
}
