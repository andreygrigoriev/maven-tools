package com.andreygrigoriev.maven.cli;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Minimal JSON parser for the web APIs the CLI reads (OSV, deps.dev, Context7). Objects become
 * {@link LinkedHashMap}, arrays {@link ArrayList}, numbers {@link Double} and literals {@link
 * Boolean} or null. Nesting is bounded so a hostile response cannot exhaust the stack.
 *
 * @author Andrey Grigoriev
 * @since 0.2.0
 */
final class JsonReader {

  private static final int MAX_DEPTH = 256;

  private final String text;
  private int at;

  private JsonReader(String text) {
    this.text = text;
  }

  /** Parses a complete JSON document. */
  static Object parse(String text) {
    JsonReader reader = new JsonReader(text);
    reader.skipWhitespace();
    Object value = reader.value(0);
    reader.skipWhitespace();
    if (reader.at != text.length()) throw reader.error("trailing characters");
    return value;
  }

  /** Parses a document that must be an object. */
  @SuppressWarnings("unchecked")
  static Map<String, Object> parseObject(String text) {
    Object value = parse(text);
    if (!(value instanceof Map)) throw new IllegalArgumentException("JSON object expected");
    return (Map<String, Object>) value;
  }

  // --- navigation helpers, tolerant of missing or mistyped members ---

  @SuppressWarnings("unchecked")
  static Map<String, Object> object(Object container, String name) {
    Object value = container instanceof Map<?, ?> map ? map.get(name) : null;
    return value instanceof Map ? (Map<String, Object>) value : null;
  }

  static List<Object> array(Object container, String name) {
    Object value = container instanceof Map<?, ?> map ? map.get(name) : null;
    return value instanceof List<?> list ? List.copyOf(nonNull(list)) : List.of();
  }

  static String string(Object container, String name) {
    Object value = container instanceof Map<?, ?> map ? map.get(name) : null;
    return value instanceof String s ? s : null;
  }

  static boolean bool(Object container, String name) {
    Object value = container instanceof Map<?, ?> map ? map.get(name) : null;
    return Boolean.TRUE.equals(value);
  }

  static Integer integer(Object container, String name) {
    Object value = container instanceof Map<?, ?> map ? map.get(name) : null;
    return value instanceof Double d ? d.intValue() : null;
  }

  private static List<Object> nonNull(List<?> list) {
    List<Object> out = new ArrayList<>(list.size());
    for (Object item : list) if (item != null) out.add(item);
    return out;
  }

  // --- parser ---

  private Object value(int depth) {
    if (depth > MAX_DEPTH) throw error("nesting too deep");
    if (at >= text.length()) throw error("unexpected end");
    char c = text.charAt(at);
    return switch (c) {
      case '{' -> object(depth);
      case '[' -> array(depth);
      case '"' -> string();
      case 't' -> literal("true", Boolean.TRUE);
      case 'f' -> literal("false", Boolean.FALSE);
      case 'n' -> literal("null", null);
      default -> {
        if (c == '-' || (c >= '0' && c <= '9')) yield number();
        throw error("unexpected character '" + c + "'");
      }
    };
  }

  private Map<String, Object> object(int depth) {
    Map<String, Object> map = new LinkedHashMap<>();
    at++;
    skipWhitespace();
    if (peek('}')) {
      at++;
      return map;
    }
    while (true) {
      skipWhitespace();
      if (!peek('"')) throw error("member name expected");
      String name = string();
      skipWhitespace();
      expect(':');
      skipWhitespace();
      map.put(name, value(depth + 1));
      skipWhitespace();
      if (peek(',')) {
        at++;
        continue;
      }
      expect('}');
      return map;
    }
  }

  private List<Object> array(int depth) {
    List<Object> list = new ArrayList<>();
    at++;
    skipWhitespace();
    if (peek(']')) {
      at++;
      return list;
    }
    while (true) {
      skipWhitespace();
      list.add(value(depth + 1));
      skipWhitespace();
      if (peek(',')) {
        at++;
        continue;
      }
      expect(']');
      return list;
    }
  }

  private String string() {
    at++;
    StringBuilder out = new StringBuilder();
    while (true) {
      if (at >= text.length()) throw error("unterminated string");
      char c = text.charAt(at++);
      if (c == '"') return out.toString();
      if (c != '\\') {
        out.append(c);
        continue;
      }
      if (at >= text.length()) throw error("unterminated escape");
      char e = text.charAt(at++);
      switch (e) {
        case '"', '\\', '/' -> out.append(e);
        case 'b' -> out.append('\b');
        case 'f' -> out.append('\f');
        case 'n' -> out.append('\n');
        case 'r' -> out.append('\r');
        case 't' -> out.append('\t');
        case 'u' -> {
          if (at + 4 > text.length()) throw error("bad unicode escape");
          try {
            out.append((char) Integer.parseInt(text.substring(at, at + 4), 16));
          } catch (NumberFormatException ex) {
            throw error("bad unicode escape");
          }
          at += 4;
        }
        default -> throw error("bad escape");
      }
    }
  }

  private Double number() {
    int start = at;
    while (at < text.length() && "+-0123456789.eE".indexOf(text.charAt(at)) >= 0) at++;
    try {
      return Double.valueOf(text.substring(start, at));
    } catch (NumberFormatException ex) {
      throw error("bad number");
    }
  }

  private Object literal(String word, Object value) {
    if (!text.startsWith(word, at)) throw error("unexpected literal");
    at += word.length();
    return value;
  }

  private void skipWhitespace() {
    while (at < text.length() && Character.isWhitespace(text.charAt(at))) at++;
  }

  private boolean peek(char c) {
    return at < text.length() && text.charAt(at) == c;
  }

  private void expect(char c) {
    if (!peek(c)) throw error("'" + c + "' expected");
    at++;
  }

  private IllegalArgumentException error(String message) {
    return new IllegalArgumentException("Invalid JSON at offset " + at + ": " + message);
  }
}
