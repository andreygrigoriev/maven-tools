package com.andreygrigoriev.maven.pom.custom;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;

/**
 * Bounded {@code ${name}} interpolation for one model.
 *
 * <p>Not Maven's regex loop: a recursive resolver with a stack of names being expanded. A name that
 * is already on the stack is a cycle; it stays unresolved and is reported. Unknown names stay
 * unresolved and are not reported here (the result assembly reports the ones that matter). Nested
 * expressions such as {@code ${a${b}}} are unsupported and stay as written, silently as in Maven:
 * build-tool syntax such as bnd's {@code ${range;[===,=+);${@}}} is common in real parents.
 *
 * <p>Budgets are checked <em>before</em> appending, so an expansion bomb never allocates its
 * output: one value may not exceed {@value #MAX_VALUE_CHARS} characters, expansion may not nest
 * deeper than {@value #MAX_DEPTH} names, and all expansion work for one model shares a total
 * character budget.
 *
 * @author Andrey Grigoriev
 * @since 3.4.0
 */
final class Interpolator {

  static final int MAX_VALUE_CHARS = 16_384;
  static final int MAX_DEPTH = 32;

  private final UnaryOperator<String> lookup;
  private final Deque<String> expanding = new ArrayDeque<>();
  private final Map<String, String> resolved = new HashMap<>();
  private final Set<String> cycles = new LinkedHashSet<>();
  private long budget;
  private int cycleHits;

  /**
   * Creates an interpolator.
   *
   * @param lookup returns the raw (uninterpolated) value of a name, or null when unknown
   * @param budget total characters all expansions of this model may produce
   */
  Interpolator(UnaryOperator<String> lookup, long budget) {
    this.lookup = lookup;
    this.budget = budget;
  }

  /**
   * Interpolates a model field. As in Maven, a field whose expansion runs into a cycle loses its
   * value (becomes null); unknown names are left as written.
   *
   * @param value the value; null is returned unchanged
   * @return the interpolated value, or null when expansion hit a cycle
   * @throws IllegalArgumentException when a size, depth or total budget is exceeded
   */
  String interpolate(String value) {
    if (value == null || !value.contains("${")) return value;
    int hitsBefore = cycleHits;
    String result = expand(value, 0);
    return cycleHits == hitsBefore ? result : null;
  }

  /**
   * Interpolates a property value. As in Maven, a property whose expansion runs into a cycle keeps
   * its original value.
   *
   * @param value the raw property value
   * @return the interpolated value, or {@code value} when expansion hit a cycle
   */
  String interpolateProperty(String value) {
    String result = interpolate(value);
    return result == null ? value : result;
  }

  /** Names that were left unresolved because they are defined in terms of themselves. */
  Set<String> cycles() {
    return cycles;
  }

  private String expand(String input, int depth) {
    if (depth > MAX_DEPTH) {
      throw new IllegalArgumentException(
          "POM property expansion exceeds the permitted size or depth");
    }
    StringBuilder output = new StringBuilder();
    int position = 0;
    int start;
    while ((start = input.indexOf("${", position)) >= 0) {
      int end = input.indexOf('}', start + 2);
      if (end < 0) break;
      append(output, input, position, start);
      String name = input.substring(start + 2, end);
      String replacement = resolve(name, depth);
      if (replacement == null) {
        append(output, input, start, end + 1);
      } else {
        append(output, replacement, 0, replacement.length());
      }
      position = end + 1;
    }
    append(output, input, position, input.length());
    return output.toString();
  }

  private String resolve(String name, int depth) {
    if (name.isEmpty()) return null;
    if (name.contains("${")) return null;
    String cached = resolved.get(name);
    if (cached != null) return cached;
    if (expanding.contains(name)) {
      cycles.add(name);
      cycleHits++;
      return null;
    }
    String raw = lookup.apply(name);
    if (raw == null) return null;
    int hitsBefore = cycleHits;
    expanding.push(name);
    String value;
    try {
      value = raw.contains("${") ? expand(raw, depth + 1) : raw;
    } finally {
      expanding.pop();
    }
    // A value cut short by a cycle depends on the expansion path, so only complete values are
    // reused.
    if (cycleHits == hitsBefore) resolved.put(name, value);
    return value;
  }

  private void append(StringBuilder output, String source, int from, int to) {
    int length = to - from;
    if (length <= 0) return;
    if (length > MAX_VALUE_CHARS - output.length() || length > budget) {
      throw new IllegalArgumentException("POM property expansion exceeds the permitted size");
    }
    budget -= length;
    output.append(source, from, to);
  }
}
