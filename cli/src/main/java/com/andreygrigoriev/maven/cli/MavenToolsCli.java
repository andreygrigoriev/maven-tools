package com.andreygrigoriev.maven.cli;

import com.andreygrigoriev.maven.pom.EffectiveDependency;
import com.andreygrigoriev.maven.pom.EffectivePomResult;
import com.andreygrigoriev.maven.pom.PomFetcher;
import com.andreygrigoriev.maven.pom.PomResolutionTimeoutException;
import com.andreygrigoriev.maven.pom.PomResolver;
import com.andreygrigoriev.maven.pom.custom.CustomModelEngine;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.function.Function;

/**
 * Command-line front end for the custom POM resolver: resolves effective dependency versions of
 * local POM files with parents and BOM imports fetched from a Maven repository. Runs without
 * frameworks or Maven's model builder, so it starts fast and compiles to a small native image.
 *
 * <pre>
 * maven-tools resolve [options] POM
 * maven-tools resolve-all [options] POM...
 * </pre>
 *
 * <p>Exit status: 0 on success, 1 when a POM could not be resolved, 2 on a usage error.
 *
 * @author Andrey Grigoriev
 * @since 3.4.0
 */
public final class MavenToolsCli {

  static final int OK = 0;
  static final int FAILED = 1;
  static final int USAGE = 2;

  static final String USAGE_TEXT =
      """
      Usage:
        maven-tools resolve [options] POM          Resolve one POM
        maven-tools resolve-all [options] POM...   Resolve the POMs of a multi-module project;
                                                   each POM is available to the others
      Options:
        --json               Print JSON instead of text
        --repo URL           Maven repository for parents and BOMs
                             (default: https://repo.maven.apache.org/maven2/,
                             or $MAVEN_TOOLS_REPOSITORY)
        --cache-dir DIR      Cache downloaded release POMs in DIR
                             (default: $MAVEN_TOOLS_CACHE_DIR; no cache when unset)
        --offline            Never contact a repository; use --sideload and the cache only
        --sideload FILE      Make an unpublished POM (a sibling module, an unreleased parent)
                             available to the resolution; repeatable
        --timeout SECONDS    Network timeout per request (default: 30)
        -h, --help           Show this help
        -V, --version        Show the version
      """;

  /** Returned by {@link #parse} for {@code --version}. */
  private static final Options VERSION_REQUESTED =
      new Options("--version", false, null, null, false, List.of(), null, List.of());

  private final PrintStream out;
  private final PrintStream err;
  private final Map<String, String> environment;
  private final Function<Options, PomFetcher> fetcherFactory;

  MavenToolsCli(
      PrintStream out,
      PrintStream err,
      Map<String, String> environment,
      Function<Options, PomFetcher> fetcherFactory) {
    this.out = out;
    this.err = err;
    this.environment = environment;
    this.fetcherFactory = fetcherFactory;
  }

  public static void main(String[] args) {
    PrintStream out = new PrintStream(System.out, true, StandardCharsets.UTF_8);
    PrintStream err = new PrintStream(System.err, true, StandardCharsets.UTF_8);
    int status = new MavenToolsCli(out, err, System.getenv(), MavenToolsCli::fetcher).run(args);
    System.exit(status);
  }

  /** Parsed command line. */
  record Options(
      String command,
      boolean json,
      String repository,
      Path cacheDirectory,
      boolean offline,
      List<Path> sideloaded,
      Duration timeout,
      List<Path> poms) {}

  int run(String[] args) {
    Options options;
    try {
      options = parse(args);
    } catch (IllegalArgumentException ex) {
      err.println("maven-tools: " + ex.getMessage());
      err.print(USAGE_TEXT);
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
    PomResolver resolver = new PomResolver(new CustomModelEngine(), fetcherFactory.apply(options));
    return "resolve".equals(options.command())
        ? resolveOne(resolver, options, poms.getFirst(), sideloaded)
        : resolveAll(resolver, options, poms, sideloaded);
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
    if (!command.equals("resolve") && !command.equals("resolve-all")) {
      throw new IllegalArgumentException("unknown command: " + command);
    }
    boolean json = false;
    boolean offline = false;
    String repository =
        environment.getOrDefault("MAVEN_TOOLS_REPOSITORY", HttpPomFetcher.DEFAULT_REPOSITORY);
    String cache = environment.get("MAVEN_TOOLS_CACHE_DIR");
    Duration timeout = Duration.ofSeconds(30);
    List<Path> sideloaded = new ArrayList<>();
    List<Path> poms = new ArrayList<>();
    for (int i = 1; i < args.length; i++) {
      String arg = args[i];
      switch (arg) {
        case "-h", "--help" -> {
          return null;
        }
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
        default -> {
          if (arg.startsWith("-") && !arg.equals("-")) {
            throw new IllegalArgumentException("unknown option: " + arg);
          }
          poms.add(Path.of(arg));
        }
      }
    }
    if (poms.isEmpty()) throw new IllegalArgumentException("missing POM file");
    if (command.equals("resolve") && poms.size() > 1) {
      throw new IllegalArgumentException("resolve takes one POM; use resolve-all for several");
    }
    return new Options(
        command,
        json,
        repository,
        cache == null || cache.isBlank() ? null : Path.of(cache).toAbsolutePath().normalize(),
        offline,
        List.copyOf(sideloaded),
        timeout,
        List.copyOf(poms));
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
