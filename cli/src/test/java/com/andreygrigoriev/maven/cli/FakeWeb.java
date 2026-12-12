package com.andreygrigoriev.maven.cli;

import java.net.URI;
import java.net.http.HttpHeaders;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * A {@link Web} that answers from canned responses: GETs by exact URL, HEADs with a Last-Modified
 * date, and OSV POSTs through a function of the request body. Anything else is a 404.
 */
final class FakeWeb extends Web {

  private final Map<String, String> gets = new LinkedHashMap<>();
  private final Map<String, String> lastModified = new LinkedHashMap<>();
  private Function<String, String> osvQuery = _ -> "{}";
  private Function<String, String> osvBatch = null;
  final List<String> requests = new ArrayList<>();

  FakeWeb get(String url, String body) {
    gets.put(url, body);
    return this;
  }

  FakeWeb published(String url, String rfc1123) {
    lastModified.put(url, rfc1123);
    return this;
  }

  /** Answers {@code /v1/query}; {@code /v1/querybatch} fails, so every version is queried. */
  FakeWeb osv(Function<String, String> query) {
    this.osvQuery = query;
    return this;
  }

  FakeWeb osvBatch(Function<String, String> batch) {
    this.osvBatch = batch;
    return this;
  }

  @Override
  Response get(URI uri, Map<String, String> headers) {
    requests.add("GET " + uri);
    String body = gets.get(uri.toString());
    return body == null ? response(404, Map.of(), "") : response(200, Map.of(), body);
  }

  @Override
  Response head(URI uri) {
    requests.add("HEAD " + uri);
    String date = lastModified.get(uri.toString());
    return date == null
        ? response(404, Map.of(), "")
        : response(200, Map.of("Last-Modified", List.of(date)), "");
  }

  @Override
  Response postJson(URI uri, String json) {
    requests.add("POST " + uri + " " + json);
    if (uri.getPath().endsWith("/querybatch")) {
      return osvBatch == null
          ? response(500, Map.of(), "")
          : response(200, Map.of(), osvBatch.apply(json));
    }
    return response(200, Map.of(), osvQuery.apply(json));
  }

  private static Response response(int status, Map<String, List<String>> headers, String body) {
    return new Response(status, HttpHeaders.of(headers, (_, _) -> true), body);
  }

  static String metadata(String... versions) {
    StringBuilder xml = new StringBuilder("<metadata><versioning><versions>");
    for (String v : versions) xml.append("<version>").append(v).append("</version>");
    return xml.append("</versions></versioning></metadata>").toString();
  }
}
