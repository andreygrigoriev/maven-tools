package com.andreygrigoriev.maven.pom;

import com.andreygrigoriev.maven.pom.raw.RawModel;
import com.andreygrigoriev.maven.pom.raw.RawPomParser;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Resolves the effective version of each declared dependency in a POM with a pluggable {@link
 * ModelEngine}. The CLI wraps this class; it has no framework dependencies.
 *
 * @author Andrey Grigoriev
 * @since 3.4.0
 */
public final class PomResolver {

  private final ModelEngine engine;
  private final PomFetcher fetcher;

  /**
   * Creates a resolver.
   *
   * @param engine the engine building effective models
   * @param fetcher source of parent and imported BOM POMs
   */
  public PomResolver(ModelEngine engine, PomFetcher fetcher) {
    this.engine = Objects.requireNonNull(engine, "engine must not be null");
    this.fetcher = Objects.requireNonNull(fetcher, "fetcher must not be null");
  }

  /**
   * Resolves one POM.
   *
   * @param pomXml the raw POM XML content
   * @return the resolved effective POM result
   * @throws IllegalArgumentException if the input is not valid POM XML or exceeds a budget
   * @throws PomResolutionTimeoutException if resolution runs out of time
   */
  public EffectivePomResult resolve(String pomXml) {
    RawModel root = RawPomParser.parse(pomXml);
    List<String> warnings = new ArrayList<>();
    EffectiveModel effective = engine.build(pomXml, fetcher, warnings);
    return EffectivePomAssembler.assemble(root, effective, warnings);
  }

  /**
   * Resolves {@code pomXml} with a bundle of sideloaded POMs available to the parent /
   * dependencyManagement / BOM-import walks. The sideloaded POMs are tried first; this resolver's
   * fetcher serves as the fallback.
   *
   * @param pomXml the raw POM XML content
   * @param sideloadedPoms sibling or unreleased POMs; may be null or empty
   * @return the resolved effective POM result
   */
  public EffectivePomResult resolve(String pomXml, List<String> sideloadedPoms) {
    if (sideloadedPoms == null || sideloadedPoms.isEmpty()) {
      return resolve(pomXml);
    }
    PomInputLimits.checkBundle(sideloadedPoms);
    return withBundle(sideloadedPoms).resolve(pomXml);
  }

  /**
   * Resolves every POM in the bundle as a primary POM, with all other POMs in the bundle available
   * as sideloaded context. Each result is independent; order matches the input list.
   *
   * @param poms the POM documents of a multi-module project
   * @return one result per POM
   */
  public List<EffectivePomResult> resolveAll(List<String> poms) {
    Objects.requireNonNull(poms, "poms must not be null");
    PomInputLimits.checkBundle(poms);
    if (poms.isEmpty()) {
      return List.of();
    }
    PomResolver bundleResolver = withBundle(poms);
    return poms.stream().map(bundleResolver::resolve).toList();
  }

  private PomResolver withBundle(List<String> poms) {
    PomFetcher composite =
        new CompositePomFetcher(List.of(InMemoryPomFetcher.fromXml(poms), fetcher));
    return new PomResolver(engine, composite);
  }
}
