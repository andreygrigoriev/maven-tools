package com.andreygrigoriev.maven.cli;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.OptionalLong;

/**
 * Small HTTP helper shared by the web clients: one JDK client, a per-request timeout, a bounded
 * body size, and one retry after a short pause on 429 and 5xx responses (honoring a {@code
 * Retry-After} of up to ten seconds). Redirects are followed, but never from HTTPS to HTTP.
 *
 * @author Andrey Grigoriev
 * @since 0.2.0
 */
class Web {

  /** Default limit for API responses (deps.dev graphs and OSV records can be large). */
  static final int MAX_BODY_BYTES = 32 * 1024 * 1024;

  private static final long MAX_RETRY_WAIT_SECONDS = 10;

  /** A response with its status, headers and (bounded) body. */
  record Response(int status, HttpHeaders headers, String body) {
    boolean ok() {
      return status >= 200 && status < 300;
    }
  }

  private final HttpClient http;
  private final Duration timeout;

  /** For test doubles that override the request methods. */
  Web() {
    this.timeout = Duration.ofSeconds(1);
    this.http = null;
  }

  Web(Duration timeout) {
    this.timeout = timeout;
    this.http =
        HttpClient.newBuilder()
            .connectTimeout(timeout)
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();
  }

  Response get(URI uri, Map<String, String> headers) {
    return send(request(uri, headers).GET().build(), MAX_BODY_BYTES);
  }

  /** Sends a HEAD request; the body is empty. */
  Response head(URI uri) {
    return send(
        request(uri, Map.of()).method("HEAD", HttpRequest.BodyPublishers.noBody()).build(), 0);
  }

  Response postJson(URI uri, String json) {
    return send(
        request(uri, Map.of("Content-Type", "application/json"))
            .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
            .build(),
        MAX_BODY_BYTES);
  }

  private HttpRequest.Builder request(URI uri, Map<String, String> headers) {
    HttpRequest.Builder builder =
        HttpRequest.newBuilder(uri).timeout(timeout).header("User-Agent", "maven-tools-cli");
    headers.forEach(builder::header);
    return builder;
  }

  private Response send(HttpRequest request, int maxBytes) {
    try {
      Response response = once(request, maxBytes);
      if (response.status() == 429 || response.status() >= 500) {
        Thread.sleep(retryWaitMillis(response.headers()));
        response = once(request, maxBytes);
      }
      return response;
    } catch (IOException ex) {
      throw new UncheckedIOException(
          "Request to " + request.uri().getHost() + " failed: " + ex.getMessage(), ex);
    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrupted", ex);
    }
  }

  private Response once(HttpRequest request, int maxBytes)
      throws IOException, InterruptedException {
    HttpResponse<InputStream> response =
        http.send(request, HttpResponse.BodyHandlers.ofInputStream());
    if ("https".equals(request.uri().getScheme()) && "http".equals(response.uri().getScheme())) {
      response.body().close();
      throw new IOException("Refusing redirect from HTTPS to HTTP: " + response.uri());
    }
    try (InputStream in = response.body()) {
      byte[] body = in.readNBytes(maxBytes + 1);
      if (body.length > maxBytes && maxBytes > 0) {
        throw new IOException("Response exceeds " + maxBytes + " bytes: " + request.uri());
      }
      return new Response(
          response.statusCode(), response.headers(), new String(body, StandardCharsets.UTF_8));
    }
  }

  private static long retryWaitMillis(HttpHeaders headers) {
    OptionalLong seconds =
        headers
            .firstValue("Retry-After")
            .map(
                value -> {
                  try {
                    return OptionalLong.of(Long.parseLong(value.trim()));
                  } catch (NumberFormatException ex) {
                    return OptionalLong.empty();
                  }
                })
            .orElse(OptionalLong.empty());
    long wait = seconds.isPresent() ? seconds.getAsLong() : 1;
    return Math.max(1, Math.min(wait, MAX_RETRY_WAIT_SECONDS)) * 1000;
  }
}
