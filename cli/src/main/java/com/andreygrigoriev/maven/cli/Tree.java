package com.andreygrigoriev.maven.cli;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * An ordered result object for the analysis commands, printed as JSON ({@link #json}) or as an
 * indented outline ({@link #text}). Null values and empty lists are left out of both, so callers
 * can put optional fields unconditionally.
 *
 * @author Andrey Grigoriev
 * @since 0.2.0
 */
final class Tree extends LinkedHashMap<String, Object> {

  /** Adds a member and returns this tree, for chaining; null values are dropped. */
  Tree with(String name, Object value) {
    if (value != null) put(name, value);
    return this;
  }

  // --- JSON ---

  static String json(Object value) {
    StringBuilder out = new StringBuilder();
    writeJson(out, value);
    return out.toString();
  }

  private static void writeJson(StringBuilder out, Object value) {
    switch (value) {
      case null -> out.append("null");
      case Map<?, ?> map -> {
        out.append('{');
        boolean first = true;
        for (Map.Entry<?, ?> entry : map.entrySet()) {
          if (entry.getValue() == null) continue;
          if (!first) out.append(',');
          first = false;
          string(out, String.valueOf(entry.getKey()));
          out.append(':');
          writeJson(out, entry.getValue());
        }
        out.append('}');
      }
      case Collection<?> list -> {
        out.append('[');
        boolean first = true;
        for (Object item : list) {
          if (!first) out.append(',');
          first = false;
          writeJson(out, item);
        }
        out.append(']');
      }
      case Double d when d == Math.rint(d) && !d.isInfinite() && Math.abs(d) < 1e15 ->
          out.append(d.longValue());
      case Number n -> out.append(n);
      case Boolean b -> out.append(b);
      case Enum<?> e -> string(out, e.name());
      default -> string(out, value.toString());
    }
  }

  private static void string(StringBuilder out, String value) {
    out.append('"');
    for (int i = 0; i < value.length(); i++) {
      char c = value.charAt(i);
      switch (c) {
        case '"' -> out.append("\\\"");
        case '\\' -> out.append("\\\\");
        case '\n' -> out.append("\\n");
        case '\r' -> out.append("\\r");
        case '\t' -> out.append("\\t");
        default -> {
          if (c < 0x20) out.append(String.format("\\u%04x", (int) c));
          else out.append(c);
        }
      }
    }
    out.append('"');
  }

  // --- text outline ---

  /** Renders a value as an indented outline of {@code name: value} lines. */
  static String text(Object value) {
    StringBuilder out = new StringBuilder();
    writeText(out, value, "");
    return out.toString().stripTrailing();
  }

  private static void writeText(StringBuilder out, Object value, String indent) {
    if (value instanceof Map<?, ?> map) {
      for (Map.Entry<?, ?> entry : map.entrySet()) {
        Object member = entry.getValue();
        if (member == null || (member instanceof Collection<?> c && c.isEmpty())) continue;
        out.append(indent).append(entry.getKey()).append(':');
        if (isScalar(member)) {
          out.append(' ').append(scalar(member)).append('\n');
        } else if (member instanceof Collection<?> list && list.stream().allMatch(Tree::isScalar)) {
          out.append(' ').append(String.join(", ", list.stream().map(Tree::scalar).toList()));
          out.append('\n');
        } else {
          out.append('\n');
          writeText(out, member, indent + "  ");
        }
      }
    } else if (value instanceof Collection<?> list) {
      for (Object item : list) {
        if (isScalar(item)) {
          out.append(indent).append("- ").append(scalar(item)).append('\n');
        } else {
          String nested = text(item).indent(indent.length() + 2);
          out.append(indent).append("- ").append(nested.substring(indent.length() + 2));
        }
      }
    } else {
      out.append(indent).append(scalar(value)).append('\n');
    }
  }

  private static boolean isScalar(Object value) {
    return !(value instanceof Map) && !(value instanceof Collection);
  }

  private static String scalar(Object value) {
    if (value instanceof Double d && d == Math.rint(d) && !d.isInfinite()) {
      return Long.toString(d.longValue());
    }
    if (value instanceof Double d) return String.format(java.util.Locale.ROOT, "%.2f", d);
    return String.valueOf(value);
  }

  /** A list of trees, for readability at call sites. */
  static List<Object> list(Collection<?> values) {
    return List.copyOf(values);
  }
}
