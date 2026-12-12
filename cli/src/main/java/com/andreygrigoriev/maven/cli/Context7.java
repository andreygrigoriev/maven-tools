package com.andreygrigoriev.maven.cli;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/**
 * Library documentation from <a href="https://context7.com">Context7</a>, the service behind
 * maven-tools-mcp's {@code resolve_library_id} and {@code query_docs} tools. Works without an API
 * key at a low rate limit; {@code CONTEXT7_API_KEY} raises it.
 *
 * @author Andrey Grigoriev
 * @since 0.2.0
 */
final class Context7 {

  private static final String API = "https://context7.com/api/v2/";

  private final Web web;
  private final String apiKey;

  Context7(Web web, String apiKey) {
    this.web = web;
    this.apiKey = apiKey == null || apiKey.isBlank() ? null : apiKey.trim();
  }

  /** Libraries matching a name, best match first. */
  Tree search(String libraryName, String query) {
    String url =
        API
            + "libs/search?libraryName="
            + encode(libraryName)
            + "&query="
            + encode(query == null || query.isBlank() ? libraryName : query);
    Map<String, Object> body = JsonReader.parseObject(get(url));
    List<Object> libraries =
        JsonReader.array(body, "results").stream()
            .limit(10)
            .map(
                r ->
                    (Object)
                        new Tree()
                            .with("id", JsonReader.string(r, "id"))
                            .with("title", JsonReader.string(r, "title"))
                            .with("description", JsonReader.string(r, "description"))
                            .with("snippets", JsonReader.integer(r, "totalSnippets"))
                            .with("trustScore", number(r, "trustScore"))
                            .with("versions", JsonReader.array(r, "versions")))
            .toList();
    return new Tree().with("query", libraryName).with("libraries", libraries);
  }

  /** Documentation snippets for a library id such as {@code /fasterxml/jackson-databind}. */
  String docs(String libraryId, String query) {
    if (!libraryId.startsWith("/")) {
      throw new IllegalArgumentException(
          "library id must start with '/', e.g. /fasterxml/jackson-databind (see: docs search)");
    }
    String url =
        API
            + "context?libraryId="
            + encode(libraryId)
            + "&query="
            + encode(query == null || query.isBlank() ? "overview" : query)
            + "&type=txt";
    return get(url).strip();
  }

  private String get(String url) {
    Web.Response response =
        web.get(
            URI.create(url),
            apiKey == null ? Map.of() : Map.of("Authorization", "Bearer " + apiKey));
    if (response.status() == 404) {
      throw new IllegalArgumentException("Context7 has no documentation for this library");
    }
    if (response.status() == 429) {
      throw new IllegalStateException(
          "Context7 rate limit reached; retry later or set CONTEXT7_API_KEY");
    }
    if (!response.ok()) {
      throw new IllegalStateException("Context7 returned HTTP " + response.status());
    }
    return response.body();
  }

  private static Object number(Object container, String name) {
    Object value = container instanceof Map<?, ?> map ? map.get(name) : null;
    return value instanceof Double ? value : null;
  }

  private static String encode(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8);
  }
}
