package com.andreygrigoriev.maven.pom;

import com.andreygrigoriev.maven.pom.custom.CustomModelEngine;
import com.andreygrigoriev.maven.pom.maven.MavenModelEngine;

/** The two effective-model engines; resolver suites run against both. */
enum Engine {
  MAVEN,
  CUSTOM;

  ModelEngine create(FetchFailurePolicy failurePolicy) {
    return switch (this) {
      case MAVEN -> new MavenModelEngine(failurePolicy);
      case CUSTOM -> new CustomModelEngine(failurePolicy);
    };
  }

  PomResolver resolver(PomFetcher fetcher) {
    return new PomResolver(create(FetchFailurePolicy.WARN), fetcher);
  }
}
