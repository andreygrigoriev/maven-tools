package com.andreygrigoriev.maven.pom.maven;

import com.andreygrigoriev.maven.model.MavenCoordinate;
import com.andreygrigoriev.maven.pom.PomFetcher;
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
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Serves real POMs for the corpus test: from the local Maven repository when present, else from a
 * download cache, else from the remote repository (then cached). Release POMs are immutable, so the
 * cache never expires.
 */
final class CorpusFetcher implements PomFetcher {

  private static final int MAX_BODY = 4 * 1024 * 1024;

  private final Path localRepository;
  private final Path cache;
  private final String remote;
  private final HttpClient http =
      HttpClient.newBuilder()
          .connectTimeout(Duration.ofSeconds(10))
          .followRedirects(HttpClient.Redirect.NORMAL)
          .build();
  private final Map<String, Optional<String>> memo = new ConcurrentHashMap<>();
  private int downloads;

  CorpusFetcher(Path localRepository, Path cache, String remote) {
    this.localRepository = localRepository;
    this.cache = cache;
    this.remote = remote.endsWith("/") ? remote : remote + "/";
  }

  int downloads() {
    return downloads;
  }

  @Override
  public Optional<String> fetch(MavenCoordinate coordinate) {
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
    try {
      if (localRepository != null && Files.isRegularFile(localRepository.resolve(path))) {
        return Optional.of(Files.readString(localRepository.resolve(path)));
      }
      Path cached = cache.resolve(path);
      if (Files.isRegularFile(cached)) return Optional.of(Files.readString(cached));
      HttpResponse<InputStream> response =
          http.send(
              HttpRequest.newBuilder(URI.create(remote + path))
                  .timeout(Duration.ofSeconds(30))
                  .GET()
                  .build(),
              HttpResponse.BodyHandlers.ofInputStream());
      try (InputStream body = response.body()) {
        if (response.statusCode() != 200) return Optional.empty();
        byte[] bytes = body.readNBytes(MAX_BODY + 1);
        if (bytes.length > MAX_BODY) return Optional.empty();
        Files.createDirectories(cached.getParent());
        Files.write(cached, bytes);
        downloads++;
        return Optional.of(new String(bytes, StandardCharsets.UTF_8));
      }
    } catch (IOException ex) {
      throw new UncheckedIOException("Could not fetch " + coordinate.toCoordinateString(), ex);
    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(ex);
    }
  }
}
