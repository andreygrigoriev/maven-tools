package com.andreygrigoriev.maven.pom;

import java.util.List;

/**
 * Builds the effective model of a root POM. Implementations: the dependency-light {@code
 * CustomModelEngine} in this module and the Apache Maven model-builder engine in {@code
 * maven-tools-pom-maven}.
 *
 * <p>Every engine must fetch parents and imported BOMs only through the given {@link PomFetcher},
 * never use {@code <relativePath>}, POM-declared repositories or host state (files, environment,
 * system properties, JDK, OS), and enforce the budgets in {@link PomInputLimits}.
 *
 * @author Andrey Grigoriev
 * @since 3.4.0
 */
@FunctionalInterface
public interface ModelEngine {

  /**
   * Builds the effective model.
   *
   * @param pomXml the root POM XML, already checked against {@link PomInputLimits}
   * @param fetcher source of parent and BOM POMs
   * @param warnings sink for non-fatal problems; every silently dropped input must add one
   * @return the effective model of the root
   * @throws IllegalArgumentException for malformed or over-budget input
   * @throws PomResolutionTimeoutException when the time budget runs out or the thread is
   *     interrupted
   */
  EffectiveModel build(String pomXml, PomFetcher fetcher, List<String> warnings);
}
