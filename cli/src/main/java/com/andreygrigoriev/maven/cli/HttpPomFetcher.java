package com.andreygrigoriev.maven.cli;

import com.andreygrigoriev.maven.model.MavenCoordinate;
import com.andreygrigoriev.maven.pom.PomFetcher;
import com.andreygrigoriev.maven.pom.PomInputLimits;
import com.andreygrigoriev.maven.util.MavenCoordinateParser;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Fetches POMs from a Maven repository over HTTP(S) with the JDK client.
 *
 * <p>Coordinates are validated as safe repository paths before any request. Bodies are read up to
 * {@value #MAX_BODY_BYTES} bytes; larger documents are refused. Results are memoized for the
 * lifetime of the fetcher, and release POMs (immutable once published) are optionally kept in a
 * disk cache. A missing POM (404) is reported as empty; transport failures throw, which the
 * resolver turns into a warning.
 *
 * @author Andrey Grigoriev
 * @since 3.4.0
 */
final class HttpPomFetcher implements PomFetcher {

  static final int MAX_BODY_BYTES = 4 * PomInputLimits.MAX_DOCUMENT_CHARS;
  static final String DEFAULT_REPOSITORY = "https://repo.maven.apache.org/maven2/";

  private final String repository;
  private final Path cacheDirectory;
  private final HttpClient http;
  private final Duration timeout;
  private final Map<String, Optional<String>> memo = new ConcurrentHashMap<>();

  HttpPomFetcher(String repository, Path cacheDirectory, Duration timeout) {
    URI uri = URI.create(repository.endsWith("/") ? repository : repository + "/");
    if (!"https".equals(uri.getScheme()) && !"http".equals(uri.getScheme())) {
      throw new IllegalArgumentException("Repository URL must be http or https: " + repository);
    }
    this.repository = uri.toString();
    this.cacheDirectory = cacheDirectory;
    this.timeout = timeout;
    this.http =
        HttpClient.newBuilder()
            .connectTimeout(timeout)
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();
  }

  @Override
  public Optional<String> fetch(MavenCoordinate coordinate) {
    MavenCoordinateParser.validateRepositoryCoordinate(coordinate);
    return memo.computeIfAbsent(coordinate.toCoordinateString(), _ -> load(coordinate));
  }

  static String path(MavenCoordinate coordinate) {
    return coordinate.groupId().replace('.', '/')
        + "/"
        + coordinate.artifactId()
        + "/"
        + coordinate.version()
        + "/"
        + coordinate.artifactId()
        + "-"
        + coordinate.version()
        + ".pom";
  }

  private Optional<String> load(MavenCoordinate coordinate) {
    String path = path(coordinate);
    boolean cacheable = cacheDirectory != null && !coordinate.version().endsWith("-SNAPSHOT");
    Path cached = cacheable ? cacheDirectory.resolve(path).normalize() : null;
    try {
      if (cached != null && cached.startsWith(cacheDirectory) && Files.isRegularFile(cached)) {
        return Optional.of(Files.readString(cached, StandardCharsets.UTF_8));
      }
      byte[] body = download(path);
      if (body == null) return Optional.empty();
      if (cached != null && cached.startsWith(cacheDirectory)) store(cached, body);
      return Optional.of(new String(body, StandardCharsets.UTF_8));
    } catch (IOException ex) {
      throw new UncheckedIOException(
          "Could not fetch " + coordinate.toCoordinateString() + ": " + ex.getMessage(), ex);
    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrupted while fetching " + path, ex);
    }
  }

  private byte[] download(String path) throws IOException, InterruptedException {
    HttpRequest request =
        HttpRequest.newBuilder(URI.create(repository + path))
            .timeout(timeout)
            .header("User-Agent", "maven-tools-cli")
            .GET()
            .build();
    HttpResponse<InputStream> response =
        http.send(request, HttpResponse.BodyHandlers.ofInputStream());
    try (InputStream in = response.body()) {
      if (response.statusCode() == 404) return null;
      if (response.statusCode() != 200) {
        throw new IOException("HTTP " + response.statusCode() + " for " + path);
      }
      byte[] body = in.readNBytes(MAX_BODY_BYTES + 1);
      if (body.length > MAX_BODY_BYTES) {
        throw new IOException("POM exceeds " + MAX_BODY_BYTES + " bytes: " + path);
      }
      return body;
    }
  }

  private static void store(Path target, byte[] body) {
    try {
      Files.createDirectories(target.getParent());
      Path temporary = Files.createTempFile(target.getParent(), ".pom", ".tmp");
      Files.write(temporary, body);
      Files.move(
          temporary, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    } catch (IOException ignored) {
      // The cache is an optimization; a read-only or full disk must not fail the resolution.
    }
  }
}
