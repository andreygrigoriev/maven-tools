package com.andreygrigoriev.maven.pom.custom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class InterpolatorTest {

  private static Interpolator over(Map<String, String> values) {
    return new Interpolator(values::get, 1_000_000);
  }

  @Test
  void expandsTransitivelyAndLeavesUnknownNames() {
    Interpolator interpolator = over(Map.of("a", "${b}.0", "b", "1"));
    assertThat(interpolator.interpolate("v${a}-${unknown}")).isEqualTo("v1.0-${unknown}");
    assertThat(interpolator.cycles()).isEmpty();
  }

  @Test
  void aCycleNullsAFieldButKeepsARawProperty() {
    Interpolator interpolator = over(Map.of("a", "${b}", "b", "${a}"));
    assertThat(interpolator.interpolate("${a}")).isNull();
    assertThat(interpolator.interpolateProperty("${b}")).isEqualTo("${b}");
    assertThat(interpolator.cycles()).isNotEmpty();
  }

  @Test
  void nestedExpressionsStayAsWritten() {
    assertThat(over(Map.of("b", "x")).interpolate("${a${b}}")).isEqualTo("${a${b}}");
  }

  @Test
  void anExpansionBombFailsBeforeAllocatingItsOutput() {
    // Each level doubles the previous one: 2^40 characters if expanded naively.
    Map<String, String> values = new HashMap<>();
    values.put("p0", "xxxxxxxxxxxxxxxx");
    for (int i = 1; i <= 40; i++) values.put("p" + i, "${p" + (i - 1) + "}${p" + (i - 1) + "}");
    assertThatThrownBy(() -> over(values).interpolate("${p40}"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("exceeds the permitted size");
  }

  @Test
  void deepChainsFail() {
    Map<String, String> values = new HashMap<>();
    for (int i = 0; i < Interpolator.MAX_DEPTH + 5; i++) values.put("p" + i, "${p" + (i + 1) + "}");
    values.put("p" + (Interpolator.MAX_DEPTH + 5), "end");
    assertThatThrownBy(() -> over(values).interpolate("${p0}"))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void theTotalBudgetIsSharedAcrossValues() {
    Interpolator interpolator = new Interpolator(Map.of("a", "x".repeat(100))::get, 250);
    interpolator.interpolate("${a}");
    interpolator.interpolate("${a}");
    assertThatThrownBy(() -> interpolator.interpolate("${a}"))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
