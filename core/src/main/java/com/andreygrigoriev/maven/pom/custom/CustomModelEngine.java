package com.andreygrigoriev.maven.pom.custom;

import com.andreygrigoriev.maven.model.MavenCoordinate;
import com.andreygrigoriev.maven.pom.EffectiveModel;
import com.andreygrigoriev.maven.pom.FetchFailurePolicy;
import com.andreygrigoriev.maven.pom.ManagedDependency;
import com.andreygrigoriev.maven.pom.ManagementKey;
import com.andreygrigoriev.maven.pom.ModelEngine;
import com.andreygrigoriev.maven.pom.PomFetcher;
import com.andreygrigoriev.maven.pom.PomInputLimits;
import com.andreygrigoriev.maven.pom.raw.RawModel;
import com.andreygrigoriev.maven.pom.raw.RawParent;
import com.andreygrigoriev.maven.pom.raw.RawPomParser;
import com.andreygrigoriev.maven.pom.raw.RawProfile;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Dependency-light effective-model engine: no {@code maven-model-builder}, no reflection, so the
 * CLI stays small as a native image.
 *
 * <p>Each model (the root and every imported BOM) is built in Maven's documented order:
 *
 * <ol>
 *   <li>parse ({@link RawPomParser}, budgets enforced while streaming);
 *   <li>walk the parent chain by coordinates, normalizing each member and injecting its {@code
 *       activeByDefault} profiles ({@link ParentChain});
 *   <li>assemble inheritance, child winning;
 *   <li>interpolate the assembled model once, with {@code project.*} bound to <em>this</em> model
 *       ({@link Interpolator});
 *   <li>import BOMs: each built as its own effective model with this same algorithm, filling only
 *       keys left open ({@link ManagementAssembler});
 *   <li>inject managed versions into dependencies without one.
 * </ol>
 *
 * <p>Out of scope and never guessed: version ranges and symbolic versions, profile activation by
 * JDK, OS, property or file (reported as warnings), settings, mirrors and POM-declared
 * repositories, transitive resolution.
 *
 * @author Andrey Grigoriev
 * @since 3.4.0
 */
public final class CustomModelEngine implements ModelEngine {

  private final FetchFailurePolicy failurePolicy;
  private final Duration timeBudget;

  /** Creates an engine that records every fetch failure as a warning. */
  public CustomModelEngine() {
    this(FetchFailurePolicy.WARN);
  }

  /**
   * Creates an engine.
   *
   * @param failurePolicy decides which fetch failures abort resolution
   */
  public CustomModelEngine(FetchFailurePolicy failurePolicy) {
    this(failurePolicy, ResolutionSession.TIME_BUDGET);
  }

  CustomModelEngine(FetchFailurePolicy failurePolicy, Duration timeBudget) {
    this.failurePolicy = Objects.requireNonNull(failurePolicy, "failurePolicy must not be null");
    this.timeBudget = Objects.requireNonNull(timeBudget, "timeBudget must not be null");
  }

  @Override
  public EffectiveModel build(String pomXml, PomFetcher fetcher, List<String> warnings) {
    RawModel root = RawPomParser.parse(pomXml);
    ResolutionSession session =
        new ResolutionSession(fetcher, failurePolicy, warnings, pomXml.length(), timeBudget);
    Built built = build(root, new LinkedHashSet<>(), session);
    WorkingModel model = built.model();
    ManagementAssembler.injectManagement(model.dependencies, built.management().entries());
    EffectiveModelValidator.validate(model, built.management().entries(), session, false);
    Map<ManagementKey, String> versions = new HashMap<>();
    for (WorkingDependency dependency : model.dependencies) {
      if (dependency.version() != null) versions.put(dependency.key(), dependency.version());
    }
    return new EffectiveModel(
        MavenCoordinate.of(model.groupId, model.artifactId, model.version),
        model.interpolatedParent,
        model.properties,
        versions,
        built.management().entries().stream().map(WorkingDependency::toManaged).toList(),
        built.management().candidates(),
        new LinkedHashSet<>(model.activeProfiles),
        built.ancestors());
  }

  private record Built(
      WorkingModel model, ManagementAssembler.Management management, List<RawModel> ancestors) {}

  /** Builds one effective model: steps 2-5 of the class description. */
  private Built build(RawModel raw, Collection<String> importing, ResolutionSession session) {
    session.checkDeadline();
    ParentChain.Assembled assembled = ParentChain.assemble(raw, session);
    WorkingModel model = assembled.model();
    interpolate(model, session);
    warnAboutUnevaluatedProfiles(raw, session);
    ManagementAssembler.Management management =
        ManagementAssembler.importManagement(
            model,
            importing,
            session,
            coordinate -> importedManagement(coordinate, importing, session));
    return new Built(model, management, assembled.ancestors());
  }

  private List<ManagedDependency> importedManagement(
      MavenCoordinate coordinate, Collection<String> importing, ResolutionSession session) {
    RawModel bom = session.load(coordinate);
    Built built = build(bom, importing, session);
    // Maven builds and validates the BOM as a complete project; a validation error fails it.
    ManagementAssembler.injectManagement(built.model().dependencies, built.management().entries());
    EffectiveModelValidator.validate(built.model(), built.management().entries(), session, true);
    return built.management().entries().stream().map(WorkingDependency::toManaged).toList();
  }

  /**
   * Interpolates the assembled model in place. Lookup order follows Maven: {@code project.*} and
   * {@code pom.*} model fields, then model properties, then unprefixed model fields such as the
   * deprecated {@code ${version}} and {@code ${parent.version}}. System properties and environment
   * variables are never read.
   */
  private static void interpolate(WorkingModel model, ResolutionSession session) {
    session.checkDeadline();
    Map<String, String> rawProperties = model.properties;
    Interpolator interpolator =
        new Interpolator(
            name -> lookup(model, rawProperties, name), PomInputLimits.MAX_RESOLUTION_CHARS);
    Map<String, String> properties = new LinkedHashMap<>();
    rawProperties.forEach(
        (key, value) -> properties.put(key, interpolator.interpolateProperty(value)));
    List<WorkingDependency> dependencies = new ArrayList<>(model.dependencies.size());
    for (WorkingDependency dependency : model.dependencies) {
      dependencies.add(dependency.interpolated(interpolator::interpolate));
    }
    List<WorkingDependency> management = new ArrayList<>(model.management.size());
    for (WorkingDependency entry : model.management) {
      management.add(entry.interpolated(interpolator::interpolate));
    }
    String groupId = interpolator.interpolate(model.groupId);
    String version = interpolator.interpolate(model.version);
    RawParent parent = model.parent;
    RawParent interpolatedParent =
        parent == null
            ? null
            : new RawParent(
                interpolator.interpolate(parent.groupId()),
                interpolator.interpolate(parent.artifactId()),
                interpolator.interpolate(parent.version()));
    model.properties = properties;
    model.dependencies = dependencies;
    model.management = management;
    model.groupId = groupId;
    model.version = version;
    model.interpolatedParent = interpolatedParent;
    String id = model.raw.coordinate().toCoordinateString();
    for (String name : interpolator.cycles()) {
      session.error(
          "Property ${" + name + "} in " + id + " is defined recursively and was left unresolved");
    }
  }

  private static String lookup(WorkingModel model, Map<String, String> properties, String name) {
    String value = null;
    if (name.startsWith("project.")) {
      value = model.field(name.substring("project.".length()));
    } else if (name.startsWith("pom.")) {
      value = model.field(name.substring("pom.".length()));
    }
    if (value == null) value = properties.get(name);
    if (value == null) value = model.field(name);
    return value;
  }

  /**
   * Profiles with host activators are never evaluated. As with the Maven engine, this is reported
   * for the model being built (the root or an imported BOM); profiles are not inherited.
   */
  private static void warnAboutUnevaluatedProfiles(RawModel raw, ResolutionSession session) {
    for (RawProfile profile : raw.profiles()) {
      if (profile.environmentActivation()) {
        session.warn(
            "Profile "
                + profile.id()
                + " has environment activation; only activeByDefault profiles are evaluated");
      }
    }
  }
}
