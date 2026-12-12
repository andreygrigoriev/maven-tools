package com.andreygrigoriev.maven.cli;

import com.andreygrigoriev.maven.model.MavenCoordinate;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Known vulnerabilities in the transitive dependencies of direct dependencies: each root's graph
 * comes from <a href="https://deps.dev">deps.dev</a>, every distinct node is assessed through
 * {@link Security}, and each finding carries the shortest path from the roots that pull it in.
 * Ported from maven-tools-mcp's {@code scan_transitive_vulnerabilities}.
 *
 * @author Andrey Grigoriev
 * @since 0.2.0
 */
final class TransitiveScan {

  static final int MAX_ROOTS = 100;
  static final int MAX_DISTINCT_NODES = 1000;
  private static final int MAX_LISTED_ROOTS = 5;
  private static final int UNREACHED = -2;

  static final String ACCURACY_CAVEAT =
      "Accuracy: each root's graph is deps.dev's resolution of that root on its own. It does not"
          + " apply your project's dependencyManagement, BOM imports, exclusions or version"
          + " mediation between roots, so your project may resolve different versions of a"
          + " transitive. Treat findings as leads to confirm with mvn dependency:tree.";

  private final Web web;
  private final Security security;

  TransitiveScan(Web web, Security security) {
    this.web = web;
    this.security = security;
  }

  private record Graph(List<Object> nodes, List<Object> edges, String error) {}

  private record Outcome(MavenCoordinate root, Graph graph, Tree failure) {}

  /** One distinct g:a:v with, per root, one shortest path from that root. */
  private static final class Node {
    final MavenCoordinate coordinate;
    final Map<String, List<String>> pathsByRoot = new LinkedHashMap<>();

    Node(MavenCoordinate coordinate) {
      this.coordinate = coordinate;
    }
  }

  Tree scan(List<MavenCoordinate> roots, boolean includeDirect) {
    if (roots.size() > MAX_ROOTS) {
      throw new IllegalArgumentException(
          "At most " + MAX_ROOTS + " dependencies per scan; got " + roots.size());
    }
    List<Outcome> outcomes =
        Batch.map(
            roots,
            this::fetch,
            ex -> new Outcome(null, null, failure(null, "UPSTREAM_ERROR", ex.getMessage())));
    List<Object> unresolved = new ArrayList<>();
    Map<String, Node> union = new LinkedHashMap<>();
    List<String> warnings = new ArrayList<>();
    int nodesWithErrors = 0;
    int unreachable = 0;
    int ignored = 0;
    int resolved = 0;
    for (Outcome outcome : outcomes) {
      if (outcome.failure() != null) {
        unresolved.add(outcome.failure());
        continue;
      }
      resolved++;
      String rootKey = outcome.root().toCoordinateString();
      Graph graph = outcome.graph();
      if (graph.error() != null && !graph.error().isBlank()) {
        warnings.add(
            "deps.dev reported an error for the graph of " + rootKey + ": " + graph.error());
      }
      int[] parent = shortestPathParents(graph.nodes().size(), graph.edges());
      for (int i = 0; i < graph.nodes().size(); i++) {
        Object node = graph.nodes().get(i);
        if (!JsonReader.array(node, "errors").isEmpty()) nodesWithErrors++;
        if (parent[i] == UNREACHED) {
          unreachable++;
          continue;
        }
        MavenCoordinate coordinate = i == 0 ? outcome.root() : coordinate(node);
        if (coordinate == null) {
          ignored++;
          continue;
        }
        List<String> path = new ArrayList<>();
        for (int at = i; at != -1; at = parent[at]) {
          path.add(at == 0 ? rootKey : label(graph.nodes().get(at)));
        }
        Collections.reverse(path);
        Node agg =
            union.computeIfAbsent(coordinate.toCoordinateString(), _ -> new Node(coordinate));
        agg.pathsByRoot.merge(rootKey, List.copyOf(path), (a, b) -> b.size() < a.size() ? b : a);
      }
    }
    if (resolved == 0 && !roots.isEmpty()) {
      throw new IllegalStateException(
          "no dependency graph could be fetched from deps.dev; no vulnerability scan was"
              + " performed, so this is not a clean result");
    }
    if (union.size() > MAX_DISTINCT_NODES) {
      throw new IllegalArgumentException(
          "The dependency graphs contain "
              + union.size()
              + " distinct versions (limit "
              + MAX_DISTINCT_NODES
              + "); split the roots into smaller groups");
    }
    Set<String> rootKeys = new HashSet<>();
    roots.forEach(r -> rootKeys.add(r.toCoordinateString()));
    List<String> scanKeys =
        union.keySet().stream().filter(k -> includeDirect || !rootKeys.contains(k)).toList();
    Map<String, Security.Assessment> assessments =
        security.scanAll(scanKeys.stream().map(k -> union.get(k).coordinate).toList());

    List<Tree> findings = new ArrayList<>();
    int unknown = 0;
    for (String key : scanKeys) {
      Security.Assessment a = assessments.get(key);
      if (a == null || a.status() == Security.Status.UNKNOWN) {
        unknown++;
      } else if (a.status() == Security.Status.VULNERABLE) {
        findings.add(finding(union.get(key), a, rootKeys.contains(key)));
      }
    }
    findings.sort(
        Comparator.comparing((Tree f) -> (Security.Severity) f.get("maxSeverity"))
            .thenComparing(f -> -(int) f.get("vulnerabilityCount"))
            .thenComparing(
                f -> f.get("groupId") + ":" + f.get("artifactId") + ":" + f.get("version")));
    int transitiveNodes = (int) union.keySet().stream().filter(k -> !rootKeys.contains(k)).count();
    List<String> notes = new ArrayList<>();
    if (transitiveNodes > 0) notes.add(ACCURACY_CAVEAT);
    if (unknown > 0) {
      notes.add(
          "Security scan unavailable for "
              + unknown
              + " dependencies; they are not assessed, NOT clean. Retry later.");
    }
    notes.addAll(warnings);
    if (nodesWithErrors > 0) {
      notes.add(
          "deps.dev flagged "
              + nodesWithErrors
              + " graph nodes with resolution errors, so those graphs may be incomplete.");
    }
    if (unreachable > 0) notes.add(unreachable + " graph nodes were unreachable and ignored.");
    if (ignored > 0) notes.add(ignored + " graph nodes were not plain Maven artifacts; skipped.");
    return new Tree()
        .with(
            "summary",
            new Tree()
                .with("rootsRequested", roots.size())
                .with("rootsResolved", resolved)
                .with("rootsFailed", unresolved.size())
                .with("transitiveNodes", transitiveNodes)
                .with("nodesScanned", scanKeys.size())
                .with("vulnerableCount", findings.size())
                .with("unknownCount", unknown)
                .with(
                    "worstSeverity",
                    findings.isEmpty() ? null : findings.getFirst().get("maxSeverity")))
        .with("findings", findings)
        .with("unresolvedRoots", unresolved)
        .with("warnings", notes);
  }

  private Outcome fetch(MavenCoordinate root) {
    String key = root.toCoordinateString();
    String url =
        "https://api.deps.dev/v3/systems/maven/packages/"
            + URLEncoder.encode(root.groupId() + ":" + root.artifactId(), StandardCharsets.UTF_8)
            + "/versions/"
            + URLEncoder.encode(root.version(), StandardCharsets.UTF_8)
            + ":dependencies";
    Web.Response response;
    try {
      response = web.get(URI.create(url), Map.of("Accept", "application/json"));
    } catch (RuntimeException ex) {
      return new Outcome(root, null, failure(key, "UPSTREAM_ERROR", ex.getMessage()));
    }
    if (response.status() == 404) {
      return new Outcome(
          root,
          null,
          failure(key, "NOT_FOUND", "deps.dev has no dependency graph for this version"));
    }
    if (!response.ok()) {
      return new Outcome(
          root,
          null,
          failure(key, "UPSTREAM_ERROR", "deps.dev returned HTTP " + response.status()));
    }
    Map<String, Object> body = JsonReader.parseObject(response.body());
    List<Object> nodes = JsonReader.array(body, "nodes");
    if (nodes.isEmpty()) {
      return new Outcome(
          root, null, failure(key, "EMPTY_GRAPH", "deps.dev returned a graph without nodes"));
    }
    return new Outcome(
        root,
        new Graph(nodes, JsonReader.array(body, "edges"), JsonReader.string(body, "error")),
        null);
  }

  private static Tree failure(String root, String reason, String message) {
    return new Tree().with("root", root).with("reason", reason).with("message", message);
  }

  private static Tree finding(Node node, Security.Assessment a, boolean isRoot) {
    List<Map.Entry<String, List<String>>> paths = new ArrayList<>(node.pathsByRoot.entrySet());
    paths.sort(
        Comparator.comparingInt((Map.Entry<String, List<String>> e) -> e.getValue().size())
            .thenComparing(Map.Entry::getKey));
    List<Tree> introducedBy =
        paths.stream()
            .limit(MAX_LISTED_ROOTS)
            .map(e -> new Tree().with("root", e.getKey()).with("path", e.getValue()))
            .toList();
    return new Tree()
        .with("groupId", node.coordinate.groupId())
        .with("artifactId", node.coordinate.artifactId())
        .with("version", node.coordinate.version())
        .with("relation", isRoot ? "ROOT" : "TRANSITIVE")
        .with("maxSeverity", a.maxSeverity() != null ? a.maxSeverity() : Security.Severity.UNKNOWN)
        .with("vulnerabilityCount", a.count())
        .with("criticalIds", a.ids(Security.Severity.CRITICAL))
        .with("highIds", a.ids(Security.Severity.HIGH))
        .with("fixedInVersion", a.fixedInVersion())
        .with("introducedBy", introducedBy)
        .with("introducedByTotal", paths.size());
  }

  /** BFS from node 0; each node's predecessor (-1 for the root, UNREACHED if unreachable). */
  private static int[] shortestPathParents(int n, List<Object> edges) {
    List<List<Integer>> adjacency = new ArrayList<>();
    for (int i = 0; i < n; i++) adjacency.add(new ArrayList<>());
    for (Object edge : edges) {
      Integer from = JsonReader.integer(edge, "fromNode");
      Integer to = JsonReader.integer(edge, "toNode");
      if (from == null) from = 0; // deps.dev omits zero-valued fields
      if (to == null) to = 0;
      if (from >= 0 && from < n && to >= 0 && to < n) adjacency.get(from).add(to);
    }
    int[] parent = new int[n];
    Arrays.fill(parent, UNREACHED);
    if (n == 0) return parent;
    parent[0] = -1;
    ArrayDeque<Integer> queue = new ArrayDeque<>(List.of(0));
    while (!queue.isEmpty()) {
      int current = queue.poll();
      for (int next : adjacency.get(current)) {
        if (parent[next] == UNREACHED) {
          parent[next] = current;
          queue.add(next);
        }
      }
    }
    return parent;
  }

  private static String label(Object node) {
    Map<String, Object> key = JsonReader.object(node, "versionKey");
    return key == null
        ? "?"
        : JsonReader.string(key, "name") + ":" + JsonReader.string(key, "version");
  }

  private static MavenCoordinate coordinate(Object node) {
    Map<String, Object> key = JsonReader.object(node, "versionKey");
    String name = JsonReader.string(key, "name");
    String version = JsonReader.string(key, "version");
    if (JsonReader.bool(node, "bundled")
        || key == null
        || !"MAVEN".equalsIgnoreCase(JsonReader.string(key, "system"))
        || name == null
        || version == null
        || version.isBlank()) {
      return null;
    }
    String[] parts = name.split(":", -1);
    if (parts.length != 2 || parts[0].isBlank() || parts[1].isBlank()) return null;
    return MavenCoordinate.of(parts[0], parts[1], version);
  }
}
