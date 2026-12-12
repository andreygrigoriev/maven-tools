# Architecture

`maven-tools` is a plain-Java command-line resolver for Maven POMs and a dependency intelligence
client for Maven Central, OSV.dev, deps.dev and Context7, plus an agent skill that drives it. It
has no framework; its only runtime dependency beyond the JDK is cvss-calculator, in the CLI. It
compiles to a native executable with GraalVM.

## Modules

| Module | Artifact | Contents |
|---|---|---|
| `core` | `maven-tools-core` | Coordinates, the raw POM parser, `PomResolver`, result assembly, the custom engine and the version comparator (with a vendored copy of Maven's `ComparableVersion`). No runtime dependencies; the build bans Maven's model builder. |
| `pom-maven` | `maven-tools-pom-maven` | `MavenModelEngine` (Apache Maven Model Builder 3.10.1) and the differential tests. Used as the test oracle only; the CLI does not depend on it. |
| `cli` | `maven-tools-cli` | The `maven-tools` command: a shaded jar and, with `-Pnative-cli`, a native executable. Also the network commands, described below. |
| `skills/maven-pom-resolve` | — | The agent skill: `SKILL.md`, a launcher that finds the executable, a multi-module summarizer and evaluation cases. |

The root POM enforces Java 25 and bans Spring artifacts in every module.

## Network commands

The dependency intelligence commands live in `cli` and share a few small classes:

| Class | Role |
|---|---|
| `Web` | `java.net.http` client: one retry on 429/5xx (honoring `Retry-After`, at most 10 s), a 32 MiB body limit, no HTTPS-to-HTTP redirects. |
| `Batch` | Runs per-coordinate work on virtual threads, 10 at a time, keeping the input order. |
| `JsonReader`, `Tree` | A minimal JSON parser for API responses, and the ordered map every command returns, printed as JSON or as an indented outline. |
| `MavenRepository`, `PomFacts` | Versions from `maven-metadata.xml` (sorted with `VersionComparator`), publish times from the POM's `Last-Modified`, and licenses, parents and relocations from POMs. |
| `Security` | OSV.dev queries. A batch query first skips clean versions; then each remaining version gets its full records, CVSS-scored, with a fixed version that OSV confirms clean. A failed query gives `UNKNOWN`, never clean. |
| `Insights` | `latest`, `exists`, `compare`, `age`, `releases`, `health`. |
| `Upgrades` | `upgrades`, built on the resolver's result: version edits plus entries that need a decision. |
| `TransitiveScan` | `vulns`: deps.dev graphs per root, BFS for shortest paths, then `Security` over every distinct node. |
| `Context7` | `docs`. |

Thresholds, scores and output fields follow maven-tools-mcp's tools, so results are comparable.
Tests use a `FakeWeb` with canned responses and never touch the network.

## Resolution flow

```text
maven-tools resolve [--sideload F]... pom.xml
  1. Read the POM files; sideloaded POMs become an in-memory bundle tried before the repository.
  2. PomResolver parses the root with RawPomParser (StAX, no DTDs, bounded size and depth).
  3. CustomModelEngine builds the effective model:
     a. Walk the parent chain (fetching each parent once), dedupe dependencies,
        apply activeByDefault profiles, inherit top-down (child wins), add super-POM defaults.
     b. Interpolate the assembled model once (project.* binds to the child; bounded expansion).
     c. Import BOMs in declaration order; each BOM is built as its own effective model and
        memoized. Direct management wins, then the first import wins, keyed by
        groupId:artifactId:type:classifier. A BOM whose build has a model error contributes
        nothing, as in Maven.
     d. Inject managed versions into the declared dependencies.
  4. EffectivePomAssembler classifies each dependency (EXPLICIT, MANAGED, EXPLICIT_OVERRIDE),
     records the managing coordinate and competing versions, the root's editable declarations
     and property overrides, and collects warnings.
  5. The CLI prints text or JSON (hand-written, so the native image needs no reflection config).
```

Only declarations in the supplied POM are analyzed: there is no transitive graph and no plugin
execution.

The following inputs are not read:
- Maven settings, mirrors and POM-declared repositories;
- `relativePath` parents (use `--sideload`);
- environment and system properties.

JDK, OS, property and file profile activations are not evaluated, and a warning names such
profiles in the root and in imported BOMs.

## Fidelity to Maven

`pom-maven` holds the custom engine to Apache Maven Model Builder's results:

- **Differential fixtures:** POM graphs, under `pom-maven/src/test/resources/differential`, that
  cover the pitfalls listed in the [design](design/custom-pom-resolver.md).
- **Fuzzer:** a seeded property-based generator of random parent/BOM graphs with colliding
  property names and management keys. CI runs 20,000 cases per build.
- **`PomCorpusIT`:** resolves a corpus of real POMs with both engines and requires identical
  results. The corpus includes Spring Boot, Spring Cloud, Jakarta EE, Jackson, Quarkus, Micronaut,
  Apache parents, Netty and others.
- **Resolver suites:** inheritance, BOMs, multi-module bundles, plugin declarations, property
  overrides, security limits and fetch failures run against both engines.

Deliberate deviations from Maven:

- A parent cycle ends the parent walk with a warning instead of failing the resolution.
- Only the super POM's `<build>` defaults are known. A POM's own `<build><directory>` and similar
  overrides are not read, and plugin configuration is not merged; only the root's plugin
  declarations are reported.
- Model validation is limited to the checks that change results: coordinates, `modelVersion`,
  missing dependency versions and id patterns.

## Input limits

Each POM is limited to:
- 1,048,576 characters;
- 64 levels of XML nesting;
- 20,000 elements.

Each resolution is limited to:
- 256 distinct parent and BOM models, sideloaded ones included;
- 4,194,304 characters of model text in total;
- a 60-second deadline.

Sideloaded bundles may hold at most 256 documents. DTDs and external entities are rejected.

Property expansion is checked before it allocates:
- 16,384 characters per value;
- nesting at most 32 levels deep;
- a shared character budget for each model.

Repository coordinates are validated as safe paths before any request.

The CLI reads at most 4 MiB per downloaded POM. It follows redirects, but not from HTTPS to HTTP.
A missing POM (404) becomes a warning, and so do other transport failures. Release POMs can be
cached on disk with `--cache-dir`; `-SNAPSHOT` POMs are never cached.

## Building and testing

```bash
./mvnw clean verify -Pci                                     # unit tests and format check
./mvnw -pl pom-maven -am verify -Pintegration -Dit.test=PomCorpusIT   # real-POM corpus (network)
./mvnw -pl cli -am -Pnative-cli package -DskipTests          # native executable
```

CI runs four jobs:
- unit tests;
- the CLI jar build;
- a parity job, which runs the corpus and an extended fuzz;
- a native build with a smoke test that also exercises the skill's scripts.
