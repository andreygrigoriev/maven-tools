package com.andreygrigoriev.maven.pom;

import com.andreygrigoriev.maven.model.MavenCoordinate;
import com.andreygrigoriev.maven.pom.raw.RawModel;
import com.andreygrigoriev.maven.pom.raw.RawPomParser;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * {@link PomFetcher} backed by a bundle of POM XML strings supplied at construction. Indexes each
 * POM by its self-declared {@code groupId:artifactId:version}, falling back to the {@code <parent>}
 * block for inherited groupId / version. Unparseable POMs are skipped: partial bundles still serve
 * hits for the POMs that parsed cleanly.
 *
 * <p>If the bundle contains multiple POMs with the same {@code groupId:artifactId:version}, the
 * last occurrence wins.
 *
 * <p>Used as the local-side of a {@link CompositePomFetcher} so callers can sideload unreleased
 * monorepo POMs alongside Maven Central as the fallback.
 *
 * @author Arvind Menon
 * @since 3.0.0
 */
public final class InMemoryPomFetcher implements PomFetcher {

  private static final System.Logger LOGGER = System.getLogger(InMemoryPomFetcher.class.getName());
  private final Map<String, String> byGav;

  private InMemoryPomFetcher(Map<String, String> byGav) {
    this.byGav = byGav;
  }

  /**
   * Indexes a bundle of POMs by their coordinates.
   *
   * @param pomXmls POM documents
   * @return a fetcher serving the bundle
   * @throws IllegalArgumentException when the bundle exceeds {@link PomInputLimits#checkBundle}
   */
  public static InMemoryPomFetcher fromXml(List<String> pomXmls) {
    Objects.requireNonNull(pomXmls, "pomXmls must not be null");
    PomInputLimits.checkBundle(pomXmls);
    Map<String, String> byGav = new HashMap<>();
    for (String xml : pomXmls) {
      Objects.requireNonNull(xml, "pomXmls must not contain null elements");
      try {
        RawModel model = RawPomParser.parse(xml);
        String key = model.id();
        if (key != null) {
          byGav.put(key, xml);
        }
      } catch (IllegalArgumentException ex) {
        LOGGER.log(System.Logger.Level.DEBUG, "Skipping unparseable sideloaded POM: {0}", ex);
      }
    }
    return new InMemoryPomFetcher(Map.copyOf(byGav));
  }

  @Override
  public Optional<String> fetch(MavenCoordinate coordinate) {
    return Optional.ofNullable(byGav.get(coordinate.toCoordinateString()));
  }
}
