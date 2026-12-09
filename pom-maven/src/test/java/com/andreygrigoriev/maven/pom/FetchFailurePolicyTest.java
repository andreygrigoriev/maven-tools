package com.andreygrigoriev.maven.pom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.UncheckedIOException;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Fetch failures in either engine: a failure the policy escalates aborts the resolution with the
 * escalated exception; any other failure, and a missing POM, become warnings.
 */
@ParameterizedClass(name = "{0} engine")
@EnumSource(Engine.class)
class FetchFailurePolicyTest {

  /** Stands in for an upstream failure that must stop the resolution (rate limit, outage). */
  static final class RateLimited extends RuntimeException {
    RateLimited() {
      super("rate limited");
    }
  }

  private static final FetchFailurePolicy ESCALATE_RATE_LIMITS =
      failure -> failure instanceof RateLimited ? failure : null;

  private static final String CHILD =
      "<project><modelVersion>4.0.0</modelVersion>"
          + "<parent><groupId>g</groupId><artifactId>parent</artifactId><version>1</version></parent>"
          + "<artifactId>app</artifactId></project>";

  private final Engine engine;

  FetchFailurePolicyTest(Engine engine) {
    this.engine = engine;
  }

  private PomResolver newResolver(PomFetcher fetcher) {
    return new PomResolver(engine.create(ESCALATE_RATE_LIMITS), fetcher);
  }

  @Test
  void anEscalatedFetchFailureAbortsTheResolution() {
    PomFetcher fetcher =
        coordinate -> {
          throw new RateLimited();
        };

    assertThatThrownBy(() -> newResolver(fetcher).resolve(CHILD)).isInstanceOf(RateLimited.class);
  }

  @Test
  void otherFetchFailuresRemainWarningsAndResolutionContinues() {
    PomFetcher fetcher =
        coordinate -> {
          throw new UncheckedIOException(new java.io.IOException("timeout"));
        };

    EffectivePomResult result = newResolver(fetcher).resolve(CHILD);

    assertThat(result.warnings()).anyMatch(w -> w.contains("g:parent:1"));
  }

  @Test
  void missingParentRemainsAWarning() {
    EffectivePomResult result = newResolver(coordinate -> Optional.empty()).resolve(CHILD);

    assertThat(result.warnings()).anyMatch(w -> w.contains("could not be fetched"));
  }
}
