package com.andreygrigoriev.maven.pom.maven;

import com.andreygrigoriev.maven.model.MavenCoordinate;
import com.andreygrigoriev.maven.pom.EffectiveModel;
import com.andreygrigoriev.maven.pom.FetchFailurePolicy;
import com.andreygrigoriev.maven.pom.ManagedDependency;
import com.andreygrigoriev.maven.pom.ManagementKey;
import com.andreygrigoriev.maven.pom.ModelEngine;
import com.andreygrigoriev.maven.pom.PomFetcher;
import com.andreygrigoriev.maven.pom.raw.RawModel;
import com.andreygrigoriev.maven.pom.raw.RawParent;
import com.andreygrigoriev.maven.pom.raw.RawPomParser;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.apache.maven.model.Dependency;
import org.apache.maven.model.InputLocation;
import org.apache.maven.model.Model;
import org.apache.maven.model.Parent;
import org.apache.maven.model.Profile;
import org.apache.maven.model.building.ModelBuildingResult;

/**
 * Effective-model engine backed by the Apache Maven model builder.
 *
 * <p>Apache Maven owns inheritance, profiles, interpolation and import precedence; {@link
 * MavenModelSession} isolates it from local files, POM-declared repositories and host state and
 * bounds its cost. This class only translates Maven's effective model into an {@link
 * EffectiveModel}, taking management provenance from Maven's input locations.
 *
 * @author Andrey Grigoriev
 * @since 3.4.0
 */
public final class MavenModelEngine implements ModelEngine {

  private final FetchFailurePolicy failurePolicy;

  /** Creates an engine that records every fetch failure as a warning. */
  public MavenModelEngine() {
    this(FetchFailurePolicy.WARN);
  }

  /**
   * Creates an engine.
   *
   * @param failurePolicy decides which fetch failures abort resolution
   */
  public MavenModelEngine(FetchFailurePolicy failurePolicy) {
    this.failurePolicy = Objects.requireNonNull(failurePolicy, "failurePolicy must not be null");
  }

  @Override
  public EffectiveModel build(String pomXml, PomFetcher fetcher, List<String> warnings) {
    MavenModelSession session = new MavenModelSession(fetcher, failurePolicy, warnings);
    ModelBuildingResult built = session.build(pomXml);
    Model effective = built.getEffectiveModel();

    Map<String, String> properties = new HashMap<>();
    effective
        .getProperties()
        .forEach((key, value) -> properties.put(key.toString(), value.toString()));

    Map<ManagementKey, String> versions = new HashMap<>();
    effective.getDependencies().stream()
        .filter(d -> d.getVersion() != null)
        .forEach(d -> versions.put(key(d), d.getVersion()));

    List<ManagedDependency> management =
        effective.getDependencyManagement() == null
            ? List.of()
            : effective.getDependencyManagement().getDependencies().stream()
                .map(d -> managed(d, effective))
                .toList();
    List<ManagedDependency> candidates =
        session.candidates(effective).stream().map(d -> managed(d, effective)).toList();

    String rootId = built.getModelIds().getFirst();
    Set<String> activeProfiles = new LinkedHashSet<>();
    built.getActivePomProfiles(rootId).stream().map(Profile::getId).forEach(activeProfiles::add);

    List<RawModel> ancestors =
        built.getModelIds().stream()
            .skip(1)
            .map(built::getRawModel)
            .filter(Objects::nonNull)
            .filter(model -> model.getArtifactId() != null)
            .map(model -> RawPomParser.parse(MavenModelSession.serialize(model)))
            .toList();

    Parent parent = effective.getParent();
    return new EffectiveModel(
        coordinate(effective),
        parent == null
            ? null
            : new RawParent(parent.getGroupId(), parent.getArtifactId(), parent.getVersion()),
        properties,
        versions,
        management,
        candidates,
        activeProfiles,
        ancestors);
  }

  private static ManagementKey key(Dependency dependency) {
    return ManagementKey.of(
        dependency.getGroupId(),
        dependency.getArtifactId(),
        dependency.getType(),
        dependency.getClassifier());
  }

  private static ManagedDependency managed(Dependency dependency, Model effective) {
    return new ManagedDependency(
        key(dependency), dependency.getVersion(), managementSource(dependency, effective));
  }

  /** The model whose XML declares the entry's {@code <version>}, from Maven's input locations. */
  private static MavenCoordinate managementSource(Dependency dependency, Model fallback) {
    InputLocation location = dependency.getLocation("version");
    if (location != null
        && location.getSource() != null
        && location.getSource().getModelId() != null) {
      String[] parts = location.getSource().getModelId().split(":");
      if (parts.length == 3) return MavenCoordinate.of(parts[0], parts[1], parts[2]);
      if (parts.length == 4) return MavenCoordinate.of(parts[0], parts[1], parts[3]);
    }
    return coordinate(fallback);
  }

  private static MavenCoordinate coordinate(Model model) {
    String groupId = model.getGroupId();
    if (groupId == null && model.getParent() != null) groupId = model.getParent().getGroupId();
    String version = model.getVersion();
    if (version == null && model.getParent() != null) version = model.getParent().getVersion();
    return MavenCoordinate.of(groupId, model.getArtifactId(), version);
  }
}
