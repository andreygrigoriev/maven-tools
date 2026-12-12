package com.andreygrigoriev.maven.cli;

import com.andreygrigoriev.maven.model.MavenCoordinate;
import com.andreygrigoriev.maven.pom.PomFetcher;
import com.andreygrigoriev.maven.pom.PomInputLimits;
import com.andreygrigoriev.maven.util.MavenCoordinateParser;
import com.andreygrigoriev.maven.version.VersionComparator;
import java.io.StringReader;
import java.net.URI;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

/**
 * Reads artifact facts from a Maven repository: the published versions (from {@code
 * maven-metadata.xml}, newest first in Maven order), a version's publish time (the {@code
 * Last-Modified} of its POM), its licenses (walking up to five parents) and relocations. Results
 * are memoized for the lifetime of the instance.
 *
 * @author Andrey Grigoriev
 * @since 0.2.0
 */
final class MavenRepository {

  static final int MAX_PARENT_DEPTH = 5;
  private static final VersionComparator VERSIONS = new VersionComparator();

  /** A license as declared in a POM. */
  record License(String name, String url) {}

  /** A {@code <distributionManagement><relocation>} to other coordinates. */
  record Relocation(String groupId, String artifactId, String version, String message) {
    String coordinate() {
      return groupId + ":" + artifactId;
    }
  }

  private final String base;
  private final Web web;
  private final PomFetcher poms;
  private final Map<String, List<String>> versions = new ConcurrentHashMap<>();
  private final Map<String, Optional<Long>> published = new ConcurrentHashMap<>();

  MavenRepository(String repository, Web web, PomFetcher poms) {
    this.base = repository.endsWith("/") ? repository : repository + "/";
    this.web = web;
    this.poms = poms;
  }

  /** All published versions, newest first; empty when the artifact is unknown. */
  List<String> versions(MavenCoordinate coordinate) {
    MavenCoordinate ga = MavenCoordinate.of(coordinate.groupId(), coordinate.artifactId());
    MavenCoordinateParser.validateRepositoryCoordinate(ga);
    return versions.computeIfAbsent(ga.toCoordinateString(), _ -> loadVersions(ga));
  }

  /** The publish time of a version in epoch milliseconds, if the repository reports one. */
  Optional<Long> publishedAt(MavenCoordinate coordinate, String version) {
    MavenCoordinate gav =
        MavenCoordinate.of(coordinate.groupId(), coordinate.artifactId(), version);
    MavenCoordinateParser.validateRepositoryCoordinate(gav);
    return published.computeIfAbsent(gav.toCoordinateString(), _ -> loadPublished(gav));
  }

  /** The POM of a version, if published. */
  Optional<String> pom(MavenCoordinate gav) {
    return poms.fetch(gav);
  }

  /** The licenses of a version, from its POM or the nearest parent that declares any. */
  List<License> licenses(MavenCoordinate gav) {
    Set<String> visited = new HashSet<>();
    MavenCoordinate current = gav;
    for (int depth = 0; depth <= MAX_PARENT_DEPTH && current != null; depth++) {
      if (!visited.add(current.toCoordinateString())) break;
      Optional<String> xml = pom(current);
      if (xml.isEmpty()) return List.of();
      PomFacts facts = PomFacts.read(xml.get());
      if (!facts.licenses().isEmpty()) return facts.licenses();
      current = facts.parent();
    }
    return List.of();
  }

  /** The relocation declared by a version's POM, unless it points at the same coordinates. */
  Optional<Relocation> relocation(MavenCoordinate gav) {
    Optional<String> xml = pom(gav);
    if (xml.isEmpty()) return Optional.empty();
    Relocation raw = PomFacts.read(xml.get()).relocation();
    if (raw == null) return Optional.empty();
    String groupId = blank(raw.groupId()) ? gav.groupId() : raw.groupId();
    String artifactId = blank(raw.artifactId()) ? gav.artifactId() : raw.artifactId();
    String version = blank(raw.version()) ? null : raw.version();
    boolean same = groupId.equals(gav.groupId()) && artifactId.equals(gav.artifactId());
    if (same && (version == null || version.equals(gav.version()))) return Optional.empty();
    return Optional.of(new Relocation(groupId, artifactId, version, raw.message()));
  }

  private List<String> loadVersions(MavenCoordinate ga) {
    String path = ga.groupId().replace('.', '/') + "/" + ga.artifactId() + "/maven-metadata.xml";
    Web.Response response = web.get(URI.create(base + path), Map.of());
    if (response.status() == 404) return List.of();
    if (!response.ok()) {
      throw new IllegalStateException(
          "Repository returned HTTP " + response.status() + " for " + ga.toCoordinateString());
    }
    List<String> found = new ArrayList<>(new LinkedHashSet<>(metadataVersions(response.body())));
    found.sort(VERSIONS.reversed());
    return List.copyOf(found);
  }

  private Optional<Long> loadPublished(MavenCoordinate gav) {
    Web.Response response = web.head(URI.create(base + HttpPomFetcher.path(gav)));
    if (!response.ok()) return Optional.empty();
    return response
        .headers()
        .firstValue("Last-Modified")
        .flatMap(
            value -> {
              try {
                return Optional.of(
                    ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME)
                        .toInstant()
                        .toEpochMilli());
              } catch (DateTimeParseException ex) {
                return Optional.empty();
              }
            });
  }

  static List<String> metadataVersions(String xml) {
    List<String> out = new ArrayList<>();
    Deque<String> path = new ArrayDeque<>();
    try {
      XMLStreamReader reader =
          PomInputLimits.newXmlInputFactory().createXMLStreamReader(new StringReader(xml));
      while (reader.hasNext()) {
        int event = reader.next();
        if (event == XMLStreamConstants.START_ELEMENT) {
          path.addLast(reader.getLocalName());
          if (path.size() == 4
              && String.join("/", path).equals("metadata/versioning/versions/version")) {
            String version = reader.getElementText().trim();
            path.removeLast();
            if (!version.isEmpty()) out.add(version);
          }
        } else if (event == XMLStreamConstants.END_ELEMENT) {
          path.pollLast();
        }
      }
    } catch (XMLStreamException ex) {
      throw new IllegalStateException("Invalid repository metadata: " + ex.getMessage(), ex);
    }
    return out;
  }

  private static boolean blank(String value) {
    return value == null || value.isBlank();
  }
}
