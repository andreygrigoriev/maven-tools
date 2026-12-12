package com.andreygrigoriev.maven.cli;

import com.andreygrigoriev.maven.model.MavenCoordinate;
import com.andreygrigoriev.maven.pom.EffectiveDependency;
import com.andreygrigoriev.maven.pom.EffectivePomResult;
import com.andreygrigoriev.maven.pom.PomFetcher;
import com.andreygrigoriev.maven.pom.PomResolutionTimeoutException;
import com.andreygrigoriev.maven.pom.PomResolver;
import com.andreygrigoriev.maven.pom.custom.CustomModelEngine;
import com.andreygrigoriev.maven.util.MavenCoordinateParser;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.function.Function;

/**
 * Command-line front end: resolves effective dependency versions of local POM files (parents and
 * BOM imports fetched from a Maven repository) and answers dependency questions from Maven Central,
 * OSV.dev, deps.dev and Context7: latest versions, upgrade plans, vulnerabilities, release age and
 * cadence, project health and library documentation. Runs without frameworks or Maven's model
 * builder, so it starts fast and compiles to a small native image.
 *
 * <p>Exit status: 0 on success, 1 when a POM or dependency could not be resolved, 2 on a usage
 * error.
 *
 * @author Andrey Grigoriev
 * @since 0.1.0
 */
public final class MavenToolsCli {

  static final int OK = 0;
  static final int FAILED = 1;
  static final int USAGE = 2;

  static final String USAGE_TEXT =
      """
      Usage: maven-tools COMMAND [options] ARGS

      POM resolution (works offline with --offline):
        resolve POM                   Effective dependency versions of one POM
        resolve-all POM...            The POMs of a multi-module project; each POM
                                      is available to the others
        upgrades POM                  Upgrade plan: version edits to make and the
                                      entries needing review (majors, conflicts,
                                      property pins, relocations, CVEs)
          --mode minor-patch|all      Updates to turn into edits (default: minor-patch)
          --min-release-age DAYS      Skip versions published less than DAYS ago
          --no-security               Skip the vulnerability scan

      Dependency intelligence (COORD is groupId:artifactId[:version]):
        latest COORD...               Latest version per release stage
          --stability S               prefer-stable (default), stable or all
        exists G:A:V...               Whether versions are published, and their stability
        compare G:A:V... | --pom POM  Current versus latest, update type, CVEs
          --stability S               prefer-stable (default), stable or all
          --no-security               Skip the vulnerability scan
        age COORD...                  Days since the latest release; fresh/current/aging/stale
          --max-age DAYS              Flag releases older than DAYS
        releases COORD                Release cadence, consistency, next-release estimate
          --months N                  Window to analyze (default: 24)
        health COORD... | --pom POM   Health score: freshness, maintenance, CVEs, licenses
          --max-age DAYS, --stability S, --no-security, --no-licenses
        vulns G:A:V... | --pom POM    Known CVEs in dependencies and their transitive
                                      dependencies, with the path that pulls each in
          --no-direct                 Report transitive dependencies only
        docs search NAME [--query Q]  Find a library's Context7 id
        docs get ID --query Q         Documentation for a Context7 library id
                                      ($CONTEXT7_API_KEY raises the rate limit)

      Options:
        --json               Print JSON instead of text
        --repo URL           Maven repository (default: https://repo.maven.apache.org/maven2/,
                             or $MAVEN_TOOLS_REPOSITORY)
        --cache-dir DIR      Cache downloaded release POMs in DIR
                             (default: $MAVEN_TOOLS_CACHE_DIR; no cache when unset)
        --offline            resolve, resolve-all: never contact a repository
        --sideload FILE      Make an unpublished POM (a sibling module, an unreleased parent)
                             available to POM resolution; repeatable
        --timeout SECONDS    Network timeout per request (default: 30)
        -h, --help           Show this help
        -V, --version        Show the version
      """;

  /** Returned by {@link #parse} for {@code --version}. */
  private static final Options VERSION_REQUESTED =
      new Options(
          "--version", false, null, null, false, List.of(), null, List.of(), List.of(), Map.of());

  private static final Set<String> COMMON = Set.of("--json", "--repo", "--cache-dir", "--timeout");

  /** The options each command accepts, besides {@link #COMMON}. */
  private static final Map<String, Set<String>> COMMANDS =
      Map.ofEntries(
          Map.entry("resolve", Set.of("--offline", "--sideload")),
          Map.entry("resolve-all", Set.of("--offline", "--sideload")),
          Map.entry(
              "upgrades", Set.of("--mode", "--min-release-age", "--no-security", "--sideload")),
          Map.entry("latest", Set.of("--stability")),
          Map.entry("exists", Set.of()),
          Map.entry("compare", Set.of("--stability", "--no-security", "--pom", "--sideload")),
          Map.entry("age", Set.of("--max-age")),
          Map.entry("releases", Set.of("--months")),
          Map.entry(
              "health",
              Set.of(
                  "--max-age",
                  "--stability",
                  "--no-security",
                  "--no-licenses",
                  "--pom",
                  "--sideload")),
          Map.entry("vulns", Set.of("--no-direct", "--pom", "--sideload")),
          Map.entry("docs", Set.of("--query")));

  /** Options that take no value. */
  private static final Set<String> SWITCHES =
      Set.of("--json", "--offline", "--no-security", "--no-licenses", "--no-direct");

  private final PrintStream out;
  private final PrintStream err;
  private final Map<String, String> environment;
  private final Function<Options, PomFetcher> fetcherFactory;
  private final Function<Options, Web> webFactory;

  MavenToolsCli(
      PrintStream out,
      PrintStream err,
      Map<String, String> environment,
      Function<Options, PomFetcher> fetcherFactory) {
    this(out, err, environment, fetcherFactory, options -> new Web(options.timeout()));
  }

  MavenToolsCli(
      PrintStream out,
      PrintStream err,
      Map<String, String> environment,
      Function<Options, PomFetcher> fetcherFactory,
      Function<Options, Web> webFactory) {
    this.out = out;
    this.err = err;
    this.environment = environment;
    this.fetcherFactory = fetcherFactory;
    this.webFactory = webFactory;
  }

  public static void main(String[] args) {
    PrintStream out = new PrintStream(System.out, true, StandardCharsets.UTF_8);
    PrintStream err = new PrintStream(System.err, true, StandardCharsets.UTF_8);
    int status = new MavenToolsCli(out, err, System.getenv(), MavenToolsCli::fetcher).run(args);
    System.exit(status);
  }

  /**
   * Parsed command line: {@code operands} are the positional arguments, {@code values} the
   * command-specific options (switches map to {@code "true"}).
   */
  record Options(
      String command,
      boolean json,
      String repository,
      Path cacheDirectory,
      boolean offline,
      List<Path> sideloaded,
      Duration timeout,
      List<Path> poms,
      List<String> operands,
      Map<String, String> values) {

    boolean has(String option) {
      return values.containsKey(option);
    }

    String value(String option) {
      return values.get(option);
    }

    Integer number(String option) {
      String value = values.get(option);
      if (value == null) return null;
      try {
        int n = Integer.parseInt(value);
        if (n < 0) throw new NumberFormatException();
        return n;
      } catch (NumberFormatException ex) {
        throw new IllegalArgumentException(option + " needs a non-negative number: " + value);
      }
    }
  }

  int run(String[] args) {
    Options options;
    try {
      options = parse(args);
    } catch (IllegalArgumentException ex) {
      err.println("maven-tools: " + ex.getMessage());
      err.println("Run 'maven-tools --help' for usage.");
      return USAGE;
    }
    if (options == null) {
      out.print(USAGE_TEXT);
      return OK;
    }
    if (options == VERSION_REQUESTED) {
      out.println("maven-tools " + version());
      return OK;
    }
    List<String> poms;
    List<String> sideloaded;
    try {
      poms = read(options.poms());
      sideloaded = read(options.sideloaded());
    } catch (UncheckedIOException ex) {
      err.println("maven-tools: " + ex.getMessage());
      return USAGE;
    }
    PomFetcher fetcher = fetcherFactory.apply(options);
    PomResolver resolver = new PomResolver(new CustomModelEngine(), fetcher);
    return switch (options.command()) {
      case "resolve" -> resolveOne(resolver, options, poms.getFirst(), sideloaded);
      case "resolve-all" -> resolveAll(resolver, options, poms, sideloaded);
      default -> analyze(options, resolver, fetcher, poms, sideloaded);
    };
  }

  /** Runs one of the network analysis commands. */
  private int analyze(
      Options options,
      PomResolver resolver,
      PomFetcher fetcher,
      List<String> poms,
      List<String> sideloaded) {
    Web web = webFactory.apply(options);
    MavenRepository repository = new MavenRepository(options.repository(), web, fetcher);
    Security security = new Security(web, repository);
    Insights insights = new Insights(repository, security);
    String path = options.poms().isEmpty() ? null : options.poms().getFirst().toString();
    try {
      boolean scan = !options.has("--no-security");
      Insights.Stability stability = stability(options.value("--stability"));
      Object result =
          switch (options.command()) {
            case "latest" -> each(options.operands(), d -> insights.latest(d, stability));
            case "exists" -> each(options.operands(), insights::exists);
            case "age" ->
                each(options.operands(), d -> insights.age(d, options.number("--max-age")));
            case "releases" ->
                insights.releasePatterns(
                    single(options.operands(), "releases"),
                    positive(options.number("--months"), 24, "--months"));
            case "compare" ->
                insights.compare(
                    dependencies(options, resolver, poms, sideloaded), stability, scan);
            case "health" ->
                insights.health(
                    dependencies(options, resolver, poms, sideloaded),
                    options.number("--max-age"),
                    stability,
                    scan,
                    !options.has("--no-licenses"));
            case "vulns" ->
                new TransitiveScan(web, security)
                    .scan(
                        dependencies(options, resolver, poms, sideloaded).stream()
                            .map(MavenToolsCli::versioned)
                            .toList(),
                        !options.has("--no-direct"));
            case "upgrades" ->
                new Tree()
                    .with("pom", path)
                    .with(
                        "recommendations",
                        new Upgrades(repository, security, insights)
                            .recommend(
                                resolver.resolve(poms.getFirst(), sideloaded),
                                mode(options.value("--mode")),
                                scan,
                                options.number("--min-release-age")));
            case "docs" -> docs(options, web);
            default -> throw new IllegalStateException("unhandled command " + options.command());
          };
      if (result instanceof String text) {
        out.println(text);
        return OK;
      }
      out.println(options.json() ? Tree.json(result) : Tree.text(result));
      return failed(result) ? FAILED : OK;
    } catch (UsageException ex) {
      err.println("maven-tools: " + ex.getMessage());
      err.println("Run 'maven-tools --help' for usage.");
      return USAGE;
    } catch (RuntimeException ex) {
      String message = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
      if (ex instanceof PomResolutionTimeoutException) message = "resolution timed out";
      if (options.json()) {
        out.println(Tree.json(new Tree().with("pom", path).with("error", message)));
      } else {
        err.println("maven-tools: " + (path != null ? path + ": " : "") + message);
      }
      return FAILED;
    }
  }

  /** A command-line mistake found after parsing (a bad option value). */
  private static final class UsageException extends RuntimeException {
    UsageException(String message) {
      super(message);
    }
  }

  private Object docs(Options options, Web web) {
    List<String> args = options.operands();
    if (args.size() != 2 || !Set.of("search", "get").contains(args.getFirst())) {
      throw new UsageException("docs needs 'search NAME' or 'get LIBRARY_ID --query Q'");
    }
    Context7 context7 = new Context7(web, environment.get("CONTEXT7_API_KEY"));
    String query = options.value("--query");
    if (args.getFirst().equals("search")) return context7.search(args.get(1), query);
    String content = context7.docs(args.get(1), query);
    if (!options.json()) return content;
    return new Tree().with("libraryId", args.get(1)).with("query", query).with("content", content);
  }

  /** One result per operand: the result itself for one, a list for several. */
  private static Object each(List<String> operands, Function<String, Tree> command) {
    if (operands.size() == 1) return command.apply(operands.getFirst());
    List<Tree> results = Batch.map(operands, command::apply, ex -> Insights.error(null, ex));
    return new Tree().with("dependencies", Insights.labeled(operands, results));
  }

  /** Whether any reported dependency could not be found or analyzed. */
  private static boolean failed(Object result) {
    if (!(result instanceof Map<?, ?> map)) return false;
    Object status = map.get("status");
    if ("not_found".equals(status) || "error".equals(status)) return true;
    return map.get("dependencies") instanceof List<?> list
        && list.stream().anyMatch(MavenToolsCli::failed);
  }

  /** The operands, or with {@code --pom} the POM's dependencies at their effective versions. */
  private static List<String> dependencies(
      Options options, PomResolver resolver, List<String> poms, List<String> sideloaded) {
    if (poms.isEmpty()) {
      if (options.operands().isEmpty()) {
        throw new UsageException(options.command() + " needs dependencies or --pom POM");
      }
      return options.operands();
    }
    EffectivePomResult resolved = resolver.resolve(poms.getFirst(), sideloaded);
    List<String> out = new ArrayList<>();
    for (EffectiveDependency d : resolved.dependencies()) {
      String version = d.effectiveVersion();
      if (version == null || version.isBlank() || version.contains("${")) continue;
      String coordinate = d.groupId() + ":" + d.artifactId() + ":" + version;
      if (!out.contains(coordinate)) out.add(coordinate);
    }
    if (out.isEmpty()) throw new IllegalArgumentException("the POM declares no dependencies");
    return out;
  }

  private static MavenCoordinate versioned(String dependency) {
    MavenCoordinate c = MavenCoordinateParser.parse(dependency);
    if (c.version() == null) {
      throw new UsageException("vulns needs groupId:artifactId:version: " + dependency);
    }
    return MavenCoordinate.of(c.groupId(), c.artifactId(), c.version());
  }

  private static String single(List<String> operands, String command) {
    if (operands.size() != 1) throw new UsageException(command + " takes one dependency");
    return operands.getFirst();
  }

  private static int positive(Integer value, int fallback, String option) {
    if (value == null) return fallback;
    if (value <= 0) throw new UsageException(option + " must be positive");
    return value;
  }

  private static Insights.Stability stability(String value) {
    if (value == null) return Insights.Stability.PREFER_STABLE;
    try {
      return Insights.Stability.parse(value);
    } catch (IllegalArgumentException ex) {
      throw new UsageException(ex.getMessage());
    }
  }

  private static Upgrades.Mode mode(String value) {
    if (value == null) return Upgrades.Mode.MINOR_PATCH;
    return switch (value.toLowerCase(java.util.Locale.ROOT).replace('_', '-')) {
      case "minor-patch" -> Upgrades.Mode.MINOR_PATCH;
      case "all" -> Upgrades.Mode.ALL;
      default -> throw new UsageException("--mode must be minor-patch or all: " + value);
    };
  }

  private int resolveOne(
      PomResolver resolver, Options options, String pom, List<String> sideloaded) {
    String path = options.poms().getFirst().toString();
    try {
      EffectivePomResult result = resolver.resolve(pom, sideloaded);
      out.println(options.json() ? Json.result(path, result) : text(path, result));
      return OK;
    } catch (IllegalArgumentException | PomResolutionTimeoutException ex) {
      return failure(options, path, ex);
    }
  }

  /**
   * Resolves each POM with every other POM of the bundle (and the sideloaded ones) available. A POM
   * that fails is reported in place and does not stop the others.
   */
  private int resolveAll(
      PomResolver resolver, Options options, List<String> poms, List<String> sideloaded) {
    List<String> bundle = new ArrayList<>(poms);
    bundle.addAll(sideloaded);
    List<String> paths = options.poms().stream().map(Path::toString).toList();
    List<String> json = new ArrayList<>();
    int status = OK;
    for (int i = 0; i < poms.size(); i++) {
      String path = paths.get(i);
      try {
        EffectivePomResult result = resolver.resolve(poms.get(i), bundle);
        if (options.json()) {
          json.add(Json.result(path, result));
        } else {
          if (i > 0) out.println();
          out.println(text(path, result));
        }
      } catch (IllegalArgumentException | PomResolutionTimeoutException ex) {
        status = FAILED;
        if (options.json()) {
          json.add(Json.error(path, message(ex)));
        } else {
          err.println("maven-tools: " + path + ": " + message(ex));
        }
      }
    }
    if (options.json()) out.println("[" + String.join(",", json) + "]");
    return status;
  }

  private static String message(RuntimeException ex) {
    return ex instanceof PomResolutionTimeoutException ? "resolution timed out" : ex.getMessage();
  }

  private int failure(Options options, String path, RuntimeException ex) {
    String message = message(ex);
    if (options.json()) {
      out.println(Json.error(path, message));
    } else {
      err.println("maven-tools: " + path + ": " + message);
    }
    return FAILED;
  }

  static String text(String path, EffectivePomResult result) {
    StringBuilder text = new StringBuilder(path).append('\n');
    if (!result.parentChain().isEmpty()) {
      text.append("  parents: ");
      text.append(
          String.join(
              " -> ", result.parentChain().stream().map(c -> c.toCoordinateString()).toList()));
      text.append('\n');
    }
    if (!result.rootImportedBoms().isEmpty()) {
      text.append("  imported BOMs: ");
      text.append(
          String.join(
              ", ", result.rootImportedBoms().stream().map(c -> c.toCoordinateString()).toList()));
      text.append('\n');
    }
    if (result.dependencies().isEmpty()) {
      text.append("  no dependencies\n");
    }
    int width =
        result.dependencies().stream()
            .mapToInt(d -> d.groupId().length() + d.artifactId().length() + 1)
            .max()
            .orElse(0);
    for (EffectiveDependency dependency : result.dependencies()) {
      String name = dependency.groupId() + ":" + dependency.artifactId();
      text.append("  ").append(name).append(" ".repeat(width - name.length() + 2));
      text.append(dependency.effectiveVersion());
      switch (dependency.source()) {
        case EXPLICIT -> text.append("  (declared)");
        case EXPLICIT_OVERRIDE -> text.append("  (declared, overrides managed)");
        case MANAGED ->
            text.append("  (managed by ")
                .append(dependency.managedBy().map(c -> c.toCoordinateString()).orElse("this POM"))
                .append(')');
      }
      if (!dependency.conflicts().isEmpty()) {
        text.append("  [")
            .append(dependency.conflicts().size())
            .append(" competing managed version(s)]");
      }
      text.append('\n');
    }
    for (String warning : result.warnings()) {
      text.append("  warning: ").append(warning).append('\n');
    }
    return text.toString().stripTrailing();
  }

  /** The version the build wrote into {@code version.properties}, or {@code unknown}. */
  static String version() {
    try (InputStream in = MavenToolsCli.class.getResourceAsStream("version.properties")) {
      if (in == null) return "unknown";
      Properties properties = new Properties();
      properties.load(in);
      return properties.getProperty("version", "unknown");
    } catch (IOException ex) {
      return "unknown";
    }
  }

  Options parse(String[] args) {
    if (args.length == 0) throw new IllegalArgumentException("missing command");
    String command = args[0];
    if (command.equals("-h") || command.equals("--help") || command.equals("help")) return null;
    if (command.equals("-V") || command.equals("--version") || command.equals("version")) {
      return VERSION_REQUESTED;
    }
    Set<String> accepted = COMMANDS.get(command);
    if (accepted == null) throw new IllegalArgumentException("unknown command: " + command);
    boolean json = false;
    boolean offline = false;
    String repository =
        environment.getOrDefault("MAVEN_TOOLS_REPOSITORY", HttpPomFetcher.DEFAULT_REPOSITORY);
    String cache = environment.get("MAVEN_TOOLS_CACHE_DIR");
    Duration timeout = Duration.ofSeconds(30);
    List<Path> sideloaded = new ArrayList<>();
    List<String> operands = new ArrayList<>();
    Map<String, String> values = new LinkedHashMap<>();
    for (int i = 1; i < args.length; i++) {
      String arg = args[i];
      if (arg.equals("-h") || arg.equals("--help")) return null;
      if (!arg.startsWith("-") || arg.equals("-")) {
        operands.add(arg);
        continue;
      }
      if (!COMMON.contains(arg) && !accepted.contains(arg)) {
        throw new IllegalArgumentException(
            (COMMANDS.values().stream().anyMatch(s -> s.contains(arg))
                ? arg + " does not apply to " + command
                : "unknown option: " + arg));
      }
      switch (arg) {
        case "--json" -> json = true;
        case "--offline" -> offline = true;
        case "--repo" -> repository = value(args, ++i, arg);
        case "--cache-dir" -> cache = value(args, ++i, arg);
        case "--sideload" -> sideloaded.add(Path.of(value(args, ++i, arg)));
        case "--timeout" -> {
          String seconds = value(args, ++i, arg);
          try {
            timeout = Duration.ofSeconds(Long.parseLong(seconds));
          } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("--timeout needs a number of seconds: " + seconds);
          }
          if (timeout.isNegative() || timeout.isZero()) {
            throw new IllegalArgumentException("--timeout must be positive");
          }
        }
        default -> values.put(arg, SWITCHES.contains(arg) ? "true" : value(args, ++i, arg));
      }
    }
    List<Path> poms = new ArrayList<>();
    switch (command) {
      case "resolve", "resolve-all", "upgrades" -> {
        if (operands.isEmpty()) throw new IllegalArgumentException("missing POM file");
        if (!command.equals("resolve-all") && operands.size() > 1) {
          throw new IllegalArgumentException(
              command + " takes one POM" + (command.equals("resolve") ? "; use resolve-all" : ""));
        }
        operands.forEach(o -> poms.add(Path.of(o)));
        operands.clear();
      }
      default -> {
        if (values.containsKey("--pom")) {
          if (!operands.isEmpty()) {
            throw new IllegalArgumentException("give dependencies or --pom, not both");
          }
          poms.add(Path.of(values.get("--pom")));
        } else if (operands.isEmpty()) {
          throw new IllegalArgumentException(
              command.equals("docs")
                  ? "docs needs 'search NAME' or 'get LIBRARY_ID --query Q'"
                  : command + " needs at least one groupId:artifactId");
        }
      }
    }
    return new Options(
        command,
        json,
        repository,
        cache == null || cache.isBlank() ? null : Path.of(cache).toAbsolutePath().normalize(),
        offline,
        List.copyOf(sideloaded),
        timeout,
        List.copyOf(poms),
        List.copyOf(operands),
        Map.copyOf(values));
  }

  private static String value(String[] args, int index, String option) {
    if (index >= args.length) throw new IllegalArgumentException(option + " needs a value");
    return args[index];
  }

  private static List<String> read(List<Path> paths) {
    List<String> documents = new ArrayList<>();
    for (Path path : paths) {
      try {
        documents.add(Files.readString(path, StandardCharsets.UTF_8));
      } catch (java.nio.file.NoSuchFileException ex) {
        throw new UncheckedIOException("no such file: " + path, ex);
      } catch (IOException ex) {
        throw new UncheckedIOException("cannot read " + path + ": " + ex.getMessage(), ex);
      }
    }
    return documents;
  }

  private static PomFetcher fetcher(Options options) {
    if (options.offline()) {
      return options.cacheDirectory() == null
          ? _ -> java.util.Optional.empty()
          : new OfflineCacheFetcher(options.cacheDirectory());
    }
    return new HttpPomFetcher(options.repository(), options.cacheDirectory(), options.timeout());
  }
}
