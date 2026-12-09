package com.andreygrigoriev.maven.pom;

import com.andreygrigoriev.maven.model.MavenCoordinate;
import com.andreygrigoriev.maven.pom.raw.RawDependency;
import com.andreygrigoriev.maven.pom.raw.RawModel;
import com.andreygrigoriev.maven.pom.raw.RawParent;
import com.andreygrigoriev.maven.pom.raw.RawPlugin;
import com.andreygrigoriev.maven.pom.raw.RawProfile;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns an engine's {@link EffectiveModel} and the raw root POM into an {@link EffectivePomResult}:
 * classifies the root's declarations, keeps their editable targets and records management
 * provenance. Engine independent.
 *
 * @author Andrey Grigoriev
 * @since 3.4.0
 */
final class EffectivePomAssembler {

  private static final Pattern EXACT_PROPERTY_REFERENCE = Pattern.compile("\\$\\{([^}]+)}");

  private EffectivePomAssembler() {}

  static EffectivePomResult assemble(
      RawModel root, EffectiveModel effective, List<String> warnings) {
    Map<String, String> properties = new HashMap<>(effective.properties());
    seedProjectProperties(effective.project(), effective.parent(), properties);
    Map<ManagementKey, ManagedEntry> managed = effectiveManagement(effective);
    List<RawDependency> declarations = new ArrayList<>(root.dependencies());
    for (RawProfile profile : root.profiles()) {
      if (effective.activeRootProfiles().contains(profile.id())) {
        declarations.addAll(profile.dependencies());
      }
    }
    List<EffectiveDependency> deps =
        declarations.stream()
            .map(
                d ->
                    classifySingleDependency(
                        d, properties, managed, effective.dependencyVersions(), warnings))
            .flatMap(Optional::stream)
            .map(dependency -> withEditability(dependency, root))
            .distinct()
            .toList();
    List<RawModel> ancestors =
        effective.ancestors().stream().filter(model -> model.artifactId() != null).toList();
    return new EffectivePomResult(
        deps,
        ancestors.stream().map(RawModel::coordinate).toList(),
        extractRootBomImports(root, properties),
        extractRootManagedDeclarations(root, properties),
        extractRootPluginDependencyDeclarations(root, properties),
        extractRootPluginDeclarations(root, properties),
        detectPropertyOverrides(ancestors, root, properties),
        warnings);
  }

  // ---------------------------------------------------------------------------------------------
  // Management provenance

  /**
   * A {@code <dependencyManagement>} entry that has been resolved, with its source POM and any
   * losing candidates from BOMs / parents that would have supplied a different version but lost to
   * the closer-ancestor / first-declared semantics.
   */
  private record ManagedEntry(
      String version, MavenCoordinate managedBy, List<ManagedAlternative> losingCandidates) {}

  private static Map<ManagementKey, ManagedEntry> effectiveManagement(EffectiveModel effective) {
    Map<ManagementKey, ManagedEntry> managed = new HashMap<>();
    for (ManagedDependency dependency : effective.dependencyManagement()) {
      if (hasUnresolvedValue(dependency.version())) continue;
      List<ManagedAlternative> alternatives =
          effective.managementCandidates().stream()
              .filter(candidate -> candidate.key().equals(dependency.key()))
              .filter(candidate -> !hasUnresolvedValue(candidate.version()))
              .map(candidate -> new ManagedAlternative(candidate.version(), candidate.source()))
              .filter(
                  candidate ->
                      !candidate.version().equals(dependency.version())
                          || !candidate.managedBy().equals(dependency.source()))
              .distinct()
              .toList();
      managed.put(
          dependency.key(),
          new ManagedEntry(dependency.version(), dependency.source(), alternatives));
    }
    return managed;
  }

  // ---------------------------------------------------------------------------------------------
  // Declared dependencies

  private static Optional<EffectiveDependency> classifySingleDependency(
      RawDependency raw,
      Map<String, String> properties,
      Map<ManagementKey, ManagedEntry> managed,
      Map<ManagementKey, String> versions,
      List<String> warnings) {
    String groupId = PropertyInterpolator.interpolate(raw.groupId(), properties);
    String artifactId = PropertyInterpolator.interpolate(raw.artifactId(), properties);
    if (hasUnresolvedValue(groupId) || hasUnresolvedValue(artifactId)) {
      warnings.add("Could not resolve dependency coordinates");
      return Optional.empty();
    }
    ManagementKey key =
        ManagementKey.of(
            groupId,
            artifactId,
            PropertyInterpolator.interpolate(raw.type(), properties),
            PropertyInterpolator.interpolate(raw.classifier(), properties));
    ManagedEntry mgmt = managed.get(key);
    String declared = raw.version();
    if (declared == null || declared.isBlank()) {
      return classifyManagedDependency(groupId, artifactId, key, mgmt, warnings);
    }
    return classifyDeclaredDependency(
        groupId, artifactId, key, mgmt, versions.getOrDefault(key, declared), properties, warnings);
  }

  private static Optional<EffectiveDependency> classifyManagedDependency(
      String groupId,
      String artifactId,
      ManagementKey key,
      ManagedEntry mgmt,
      List<String> warnings) {
    if (mgmt == null) {
      warnings.add("No version for " + key.display() + " and no managed entry found — skipped");
      return Optional.empty();
    }
    return Optional.of(
        new EffectiveDependency(
            groupId,
            artifactId,
            mgmt.version(),
            Source.MANAGED,
            Optional.of(mgmt.managedBy()),
            mgmt.losingCandidates()));
  }

  private static Optional<EffectiveDependency> classifyDeclaredDependency(
      String groupId,
      String artifactId,
      ManagementKey key,
      ManagedEntry mgmt,
      String declared,
      Map<String, String> properties,
      List<String> warnings) {
    String resolved = PropertyInterpolator.interpolate(declared, properties);
    // Heuristic: residual "${" means interpolation left a placeholder unresolved — no real Maven
    // version string contains it.
    if (resolved == null || resolved.isBlank() || resolved.contains("${")) {
      warnings.add("Could not resolve version for " + key.display() + " (raw: " + declared + ")");
      return Optional.empty();
    }
    Source source = mgmt == null ? Source.EXPLICIT : Source.EXPLICIT_OVERRIDE;
    Optional<MavenCoordinate> managedBy =
        mgmt == null ? Optional.empty() : Optional.of(mgmt.managedBy());
    // For EXPLICIT_OVERRIDE, surface BOTH the winning managed entry AND its losers so the caller
    // can see every candidate version their override is choosing against. For EXPLICIT (no managed
    // entry at all) conflicts is empty.
    List<ManagedAlternative> conflicts = mgmt == null ? List.of() : prependWinnerToConflicts(mgmt);
    return Optional.of(
        new EffectiveDependency(groupId, artifactId, resolved, source, managedBy, conflicts));
  }

  private static List<ManagedAlternative> prependWinnerToConflicts(ManagedEntry mgmt) {
    List<ManagedAlternative> all = new ArrayList<>(mgmt.losingCandidates().size() + 1);
    all.add(new ManagedAlternative(mgmt.version(), mgmt.managedBy()));
    all.addAll(mgmt.losingCandidates());
    return all;
  }

  private static EffectiveDependency withEditability(
      EffectiveDependency dependency, RawModel root) {
    List<RawDependency> matches =
        root.dependencies().stream()
            .filter(
                raw ->
                    dependency.groupId().equals(raw.groupId())
                        && dependency.artifactId().equals(raw.artifactId()))
            .toList();
    boolean editable =
        matches.size() == 1
            && hasEditableVersion(matches.getFirst(), root)
            && RawDependency.DEFAULT_TYPE.equals(matches.getFirst().typeOrDefault())
            && matches.getFirst().classifier() == null;
    return new EffectiveDependency(
        dependency.groupId(),
        dependency.artifactId(),
        dependency.effectiveVersion(),
        dependency.source(),
        dependency.managedBy(),
        dependency.conflicts(),
        editable);
  }

  private static boolean hasEditableVersion(RawDependency declaration, RawModel root) {
    String version = declaration.version();
    if (version == null) return false;
    if (!version.contains("${")) return true;
    Matcher reference = EXACT_PROPERTY_REFERENCE.matcher(version);
    return reference.matches()
        && root.properties().containsKey(reference.group(1))
        && !root.properties().get(reference.group(1)).contains("${");
  }

  // ---------------------------------------------------------------------------------------------
  // Property overrides

  /**
   * Finds root {@code <properties>} that shadow a property defined by an ancestor which uses it as
   * an exact {@code ${name}} version (in dependency management, import-scope BOM entries,
   * dependencies, or plugins / plugin management). Profile properties are ignored.
   */
  private static List<PropertyOverride> detectPropertyOverrides(
      List<RawModel> ancestors, RawModel root, Map<String, String> effectiveProperties) {
    if (ancestors.isEmpty() || root.properties().isEmpty()) {
      return List.of();
    }
    Map<String, Set<String>> usages = new LinkedHashMap<>();
    for (RawModel ancestor : ancestors) {
      collectVersionPropertyUsages(ancestor, root, usages);
    }
    List<PropertyOverride> result = new ArrayList<>();
    for (Map.Entry<String, Set<String>> usage : usages.entrySet()) {
      String name = usage.getKey();
      if (name.startsWith("project.") || name.startsWith("pom.")) continue;
      int definer = nearestDefiner(ancestors, name);
      if (definer < 0 || usage.getValue().isEmpty()) continue;
      List<String> all = List.copyOf(usage.getValue());
      String pinned =
          PropertyInterpolator.interpolate(
              root.properties().getOrDefault(name, "").trim(), effectiveProperties);
      result.add(
          new PropertyOverride(
              name,
              pinned,
              inheritedValue(ancestors, definer, name),
              ancestors.get(definer).coordinate().toCoordinateString(),
              all.subList(0, Math.min(all.size(), PropertyOverride.MAX_AFFECTS)),
              all.size()));
    }
    return List.copyOf(result);
  }

  private static int nearestDefiner(List<RawModel> ancestors, String name) {
    for (int i = 0; i < ancestors.size(); i++) {
      if (ancestors.get(i).properties().containsKey(name)) return i;
    }
    return -1;
  }

  /** Interpolates the ancestor's raw value against that ancestor's own inheritance chain. */
  private static String inheritedValue(List<RawModel> ancestors, int definer, String name) {
    Map<String, String> context = new HashMap<>();
    for (int i = ancestors.size() - 1; i >= definer; i--) {
      ancestors.get(i).properties().forEach((key, value) -> context.put(key, value.trim()));
    }
    RawModel definingModel = ancestors.get(definer);
    seedProjectProperties(definingModel.coordinate(), definingModel.parent(), context);
    try {
      String value = PropertyInterpolator.interpolate(context.get(name), context);
      return hasUnresolvedValue(value) ? null : value;
    } catch (IllegalArgumentException _) {
      return null;
    }
  }

  private static void collectVersionPropertyUsages(
      RawModel ancestor, RawModel root, Map<String, Set<String>> usages) {
    Map<String, String> context = new HashMap<>();
    seedProjectProperties(ancestor.coordinate(), ancestor.parent(), context);
    ancestor.properties().forEach((key, value) -> context.put(key, value.trim()));
    List<RawDependency> declarations = new ArrayList<>(ancestor.dependencies());
    declarations.addAll(ancestor.dependencyManagement());
    for (RawDependency dependency : declarations) {
      recordUsage(
          dependency.version(),
          dependency.groupId(),
          dependency.artifactId(),
          context,
          root,
          usages);
    }
    List<RawPlugin> plugins = new ArrayList<>(ancestor.plugins());
    plugins.addAll(ancestor.pluginManagement());
    for (RawPlugin plugin : plugins) {
      recordUsage(
          plugin.version(), plugin.groupIdOrDefault(), plugin.artifactId(), context, root, usages);
    }
  }

  private static void recordUsage(
      String version,
      String groupId,
      String artifactId,
      Map<String, String> context,
      RawModel root,
      Map<String, Set<String>> usages) {
    if (version == null) return;
    Matcher reference = EXACT_PROPERTY_REFERENCE.matcher(version.trim());
    if (!reference.matches() || !root.properties().containsKey(reference.group(1))) return;
    String group = PropertyInterpolator.interpolate(groupId, context);
    String artifact = PropertyInterpolator.interpolate(artifactId, context);
    if (hasUnresolvedValue(group) || hasUnresolvedValue(artifact)) return;
    usages
        .computeIfAbsent(reference.group(1), _ -> new LinkedHashSet<>())
        .add(group + ":" + artifact);
  }

  // ---------------------------------------------------------------------------------------------
  // Root declarations with edit targets

  /** Collects directly-editable dependencies from root build plugins and plugin management. */
  private static List<PluginDependencyDeclaration> extractRootPluginDependencyDeclarations(
      RawModel root, Map<String, String> properties) {
    List<PluginDependencyDeclaration> declarations = new ArrayList<>();
    declarations.addAll(
        extractPluginDependencies(
            root.plugins(), root, properties, PluginDependencyDeclaration.BUILD_PLUGINS));
    declarations.addAll(
        extractPluginDependencies(
            root.pluginManagement(),
            root,
            properties,
            PluginDependencyDeclaration.PLUGIN_MANAGEMENT));
    return List.copyOf(declarations);
  }

  /**
   * Collects directly-editable plugin versions from the root POM's {@code <build><plugins>} and
   * {@code <build><pluginManagement><plugins>}. Profiles and reporting plugins are not included.
   * Plugins without a {@code <version>}, with an inherited-property or compound-expression version,
   * or with a version range / symbolic version have no safe edit target and are skipped.
   */
  private static List<PluginDeclaration> extractRootPluginDeclarations(
      RawModel root, Map<String, String> properties) {
    List<PluginDeclaration> declarations = new ArrayList<>();
    for (RawPlugin plugin : root.plugins()) {
      toPluginDeclaration(plugin, root, properties, PluginDeclaration.BUILD_PLUGINS)
          .ifPresent(declarations::add);
    }
    for (RawPlugin plugin : root.pluginManagement()) {
      toPluginDeclaration(plugin, root, properties, PluginDeclaration.PLUGIN_MANAGEMENT)
          .ifPresent(declarations::add);
    }
    return List.copyOf(declarations);
  }

  private static Optional<PluginDeclaration> toPluginDeclaration(
      RawPlugin plugin, RawModel root, Map<String, String> properties, String declaredIn) {
    String declaredVersion = plugin.version();
    if (declaredVersion == null || declaredVersion.isBlank()) {
      return Optional.empty();
    }
    declaredVersion = declaredVersion.trim();
    String groupId =
        plugin.groupId() == null
            ? PluginDeclaration.DEFAULT_GROUP_ID
            : PropertyInterpolator.interpolate(plugin.groupId(), properties);
    String artifactId = PropertyInterpolator.interpolate(plugin.artifactId(), properties);
    String version = PropertyInterpolator.interpolate(declaredVersion, properties);
    if (hasUnresolvedValue(groupId)
        || hasUnresolvedValue(artifactId)
        || hasUnresolvedValue(version)
        || isSymbolicOrRangeVersion(version)) {
      return Optional.empty();
    }
    Matcher propertyReference = EXACT_PROPERTY_REFERENCE.matcher(declaredVersion);
    if (propertyReference.matches()) {
      String propertyName = propertyReference.group(1);
      if (root.properties().containsKey(propertyName)) {
        return Optional.of(
            PluginDeclaration.property(groupId, artifactId, version, propertyName, declaredIn));
      }
      return Optional.empty();
    }
    if (declaredVersion.contains("${")) {
      return Optional.empty();
    }
    return Optional.of(PluginDeclaration.literal(groupId, artifactId, version, declaredIn));
  }

  private static boolean isSymbolicOrRangeVersion(String version) {
    return version.startsWith("[")
        || version.startsWith("(")
        || "LATEST".equals(version)
        || "RELEASE".equals(version);
  }

  private static List<PluginDependencyDeclaration> extractPluginDependencies(
      List<RawPlugin> plugins, RawModel root, Map<String, String> properties, String declaredIn) {
    return plugins.stream()
        .flatMap(
            plugin ->
                plugin.dependencies().stream()
                    .map(
                        dependency ->
                            toPluginDependencyDeclaration(
                                dependency, plugin, root, properties, declaredIn))
                    .flatMap(Optional::stream))
        .toList();
  }

  private static Optional<PluginDependencyDeclaration> toPluginDependencyDeclaration(
      RawDependency dependency,
      RawPlugin plugin,
      RawModel root,
      Map<String, String> properties,
      String declaredIn) {
    String groupId = PropertyInterpolator.interpolate(dependency.groupId(), properties);
    String artifactId = PropertyInterpolator.interpolate(dependency.artifactId(), properties);
    String version = PropertyInterpolator.interpolate(dependency.version(), properties);
    String pluginGroupId = PropertyInterpolator.interpolate(plugin.groupIdOrDefault(), properties);
    String pluginArtifactId = PropertyInterpolator.interpolate(plugin.artifactId(), properties);
    if (hasUnresolvedValue(groupId)
        || hasUnresolvedValue(artifactId)
        || hasUnresolvedValue(version)
        || hasUnresolvedValue(pluginGroupId)
        || hasUnresolvedValue(pluginArtifactId)) {
      return Optional.empty();
    }

    String declaredVersion = dependency.version();
    Matcher propertyReference = EXACT_PROPERTY_REFERENCE.matcher(declaredVersion);
    if (propertyReference.matches()) {
      String propertyName = propertyReference.group(1);
      if (root.properties().containsKey(propertyName)) {
        return Optional.of(
            PluginDependencyDeclaration.property(
                groupId,
                artifactId,
                version,
                propertyName,
                pluginGroupId,
                pluginArtifactId,
                declaredIn));
      }
      return Optional.empty();
    }
    if (declaredVersion.contains("${")) {
      return Optional.empty();
    }
    return Optional.of(
        PluginDependencyDeclaration.literal(
            groupId, artifactId, version, pluginGroupId, pluginArtifactId, declaredIn));
  }

  /**
   * Collects directly-editable, non-import entries from the root POM's {@code
   * <dependencyManagement>}. An exact {@code ${property}} reference is actionable only when that
   * property is declared by the root POM itself; inherited and compound expressions have no safe,
   * unambiguous edit target in the input file.
   */
  private static List<ManagedDeclaration> extractRootManagedDeclarations(
      RawModel root, Map<String, String> properties) {
    return root.dependencyManagement().stream()
        .filter(d -> !d.isBomImport())
        .map(d -> toManagedDeclaration(d, root, properties))
        .flatMap(Optional::stream)
        .toList();
  }

  private static Optional<ManagedDeclaration> toManagedDeclaration(
      RawDependency dependency, RawModel root, Map<String, String> properties) {
    String groupId = PropertyInterpolator.interpolate(dependency.groupId(), properties);
    String artifactId = PropertyInterpolator.interpolate(dependency.artifactId(), properties);
    String version = PropertyInterpolator.interpolate(dependency.version(), properties);
    if (hasUnresolvedValue(groupId)
        || hasUnresolvedValue(artifactId)
        || hasUnresolvedValue(version)) {
      return Optional.empty();
    }

    String declaredVersion = dependency.version();
    Matcher propertyReference = EXACT_PROPERTY_REFERENCE.matcher(declaredVersion);
    if (propertyReference.matches()) {
      String propertyName = propertyReference.group(1);
      if (root.properties().containsKey(propertyName)) {
        return Optional.of(ManagedDeclaration.property(groupId, artifactId, version, propertyName));
      }
      return Optional.empty();
    }
    if (declaredVersion.contains("${")) {
      return Optional.empty();
    }
    return Optional.of(ManagedDeclaration.literal(groupId, artifactId, version));
  }

  /**
   * Collects BOM coordinates imported directly by {@code root}'s {@code <dependencyManagement>} via
   * {@code <scope>import</scope><type>pom</type>}. Transitively-imported BOMs are intentionally
   * excluded — only what's in the user's POM file is user-controllable.
   */
  private static List<MavenCoordinate> extractRootBomImports(
      RawModel root, Map<String, String> properties) {
    List<MavenCoordinate> imports = new ArrayList<>();
    for (RawDependency d : root.dependencyManagement()) {
      if (!d.isBomImport()) continue;
      String g = PropertyInterpolator.interpolate(d.groupId(), properties);
      String a = PropertyInterpolator.interpolate(d.artifactId(), properties);
      String v = PropertyInterpolator.interpolate(d.version(), properties);
      if (g != null && a != null && v != null) imports.add(MavenCoordinate.of(g, a, v));
    }
    return List.copyOf(imports);
  }

  // ---------------------------------------------------------------------------------------------
  // Helpers

  private static boolean hasUnresolvedValue(String value) {
    return value == null || value.isBlank() || value.contains("${");
  }

  /**
   * Seeds the model expressions Maven resolves without a property, so that declarations like {@code
   * ${project.version}} or {@code ${project.parent.version}} interpolate against the actual POM
   * coordinates. {@code project.*} and the deprecated {@code pom.*} alias take precedence over
   * same-named properties; the deprecated unprefixed forms ({@code ${version}}, {@code
   * ${parent.version}}) only apply when no property of that name exists, matching Maven's lookup
   * order.
   */
  private static void seedProjectProperties(
      MavenCoordinate project, RawParent parent, Map<String, String> sink) {
    Map<String, String> fields = new LinkedHashMap<>();
    if (project.groupId() != null) fields.put("groupId", project.groupId());
    if (project.artifactId() != null) fields.put("artifactId", project.artifactId());
    if (project.version() != null) fields.put("version", project.version());
    if (parent != null) {
      if (parent.groupId() != null) fields.put("parent.groupId", parent.groupId());
      if (parent.artifactId() != null) fields.put("parent.artifactId", parent.artifactId());
      if (parent.version() != null) fields.put("parent.version", parent.version());
    }
    fields.forEach(
        (name, value) -> {
          sink.put("project." + name, value);
          sink.put("pom." + name, value);
          sink.putIfAbsent(name, value);
        });
  }
}
