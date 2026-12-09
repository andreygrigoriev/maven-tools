# Draft design: dependency-light effective-POM resolver

Status: **implemented** (see [architecture](../architecture.md)). This is the original design
record, written while the code was part of
[maven-tools-mcp](https://github.com/arvindand/maven-tools-mcp). The MCP server it refers to, and the performance review that motivated it, have since
been removed; the project is now the CLI and its agent skill.

Goal: resolve the effective version of each declared dependency in a POM without
`maven-model-builder`, so a native-image CLI stays small. The MCP server keeps using the
Apache-backed resolver.

## 1. Why this needs care: history of the old resolver

The project already had a custom resolver (`EffectivePomResolver`, 695 lines at its largest, modeled on
maxxq-maven). It was written on 2026-05-13/14 in about 30 commits and replaced on 2026-09-06
(`b1937d0`) after a review. The review reproduced several wrong answers that the existing tests
did not cover. Those are the pitfalls this design must avoid. Findings come from the commit
messages and `docs/reviews/2026-09-06-code-review.md` in `b1937d0`.

| # | Pitfall | Where it came from | Required behavior |
|---|---|---|---|
| P1 | `${project.version}` in an imported BOM resolved against the *importer* (Spring AI BOM returned 3.0.0 instead of 1.1.6) | `5514ae9` | `project.*` is bound to the POM that contains the expression. |
| P2 | An importer's `<properties>` overrode an imported BOM's own property (importer `lib.version=9`, BOM `lib.version=1`: tool said 9, Maven says 1) | review finding 5 | Build the BOM's **own effective model** (its own parents, properties, interpolation) first; only then take its managed entries. Importer properties do not leak in. |
| P3 | An earlier BOM import won over a direct `dependencyManagement` entry (tool said 1, Maven says 2) | review finding 6 | Direct and inherited management is assembled first; imports only fill gaps. First import wins between imports. Order in the document must not matter for direct entries. |
| P4 | Management keyed by `groupId:artifactId` merged `jar` and `test-jar`/classifier entries | `1f644da` | Key is `(groupId, artifactId, type, classifier)`, with defaults `jar` and empty classifier. |
| P5 | Imported BOMs did not walk their own `<parent>` (spring-cloud-dependencies, Jakarta BOMs) | `d6a00de` | Imports use the same full model build as the root. |
| P6 | Cyclic BOM imports overflowed the stack | `939344c` | Visited set plus a model-count cap. |
| P7 | Coordinates written as `${lib.group}` did not match managed entries and the dependency was dropped silently | review finding 7 | Interpolate the whole relevant model (group, artifact, type, classifier, version) **before** keying. |
| P8 | Dependencies in an `activeByDefault` profile disappeared with no warning | review finding 7 | Evaluate default profiles, and warn about every profile that was not evaluated. |
| P9 | Silent drops (depth cap, unresolvable managed version, BOM 404) | `cb3ff05` | Every drop produces a warning in the result. Never return an apparently complete answer. |
| P10 | Ten-pass interpolation bounded passes but not size: `a=${a}${a}${a}${a}` gave 4,194,304 chars from 16 | review finding 3 | Detect recursive properties, cap per-value and total expansion before appending. |
| P11 | The 64-model cap was too low: Spring Boot 4.1's BOM alone needs 59 parent and BOM models | `39f3abe` | Cap at 256, with character and time budgets as the real bound. |
| P12 | Untrusted POMs: DTD/XXE, deep nesting, huge files, `<relativePath>` pointing at local files, `<repositories>` pointing at internal hosts, file/env/JDK profile activators reading the host | `MavenModelSecurityTest` | Ignore all three; see section 6. |
| P13 | Licenses read with a regex broke on reordered fields, comments and CDATA | review | Use a real XML parser everywhere. |

Two lessons beyond the list:
- Reasoning about Maven by reading its docs was not enough; the bugs were found by **comparing
  against the real model builder on synthetic POMs**. The test strategy in section 7 is built
  around that.
- A deliberate-but-wrong behavior (P2 was documented as intentional in the old guidance) survived
  because there was no oracle. An oracle is mandatory.

## 2. Scope

In scope (parity with the current tools' needs):
- Parent chain by coordinates, with `relativePath` ignored.
- Properties: model `<properties>`, `project.*`, `parent.*` (deprecated alias), built-ins.
- `dependencyManagement`: inheritance, direct entries, BOM imports (`scope=import`, `type=pom`),
  nested imports.
- Declared `<dependencies>` with effective version, classification (`EXPLICIT`, `MANAGED`,
  `EXPLICIT_OVERRIDE`), managing coordinate, and losing candidates from competing BOMs.
- Root `<build><plugins>` / `<pluginManagement>` and plugin-level dependencies (as now, owner
  tracked).
- `activeByDefault` profiles only; other profiles produce a warning.
- Sideloaded POM bundle taking precedence over the repository (multi-module use case).

Out of scope, reported as warnings (never guessed):
- Version ranges, `LATEST`, `RELEASE`, `SNAPSHOT` resolution.
- Profile activation by JDK, OS, property, file or `-P`.
- Settings, mirrors, repository declarations inside POMs.
- Transitive dependency resolution, scope mediation.
- Maven 4 (`4.1.0` model) features beyond reading the common subset.

## 3. Architecture

Keep the existing seams so the MCP and CLI front ends can share the core:

```
PomFetcher (coordinate -> Optional<String xml>)     existing interface
  |
RawPom parser (StAX)  ->  RawModel (immutable records)
  |
ModelBuilder (this design)
  |-- ParentChain       (inheritance assembly)
  |-- Interpolator      (bounded, per model)
  |-- ManagementAssembler (direct + inherited, then imports)
  |
EffectivePomResult      existing result types, unchanged
```

The result types (`EffectivePomResult`, `EffectiveDependency`, `ManagedDeclaration`,
`PluginDependencyDeclaration`, `Source`) stay as they are; the front ends and the upgrade
recommender consume only those.

Module layout (also the prerequisite for the CLI): extract `pom/`, `util/VersionComparator`,
`MavenCoordinate` and the result records into a Spring-free `core` module. The Spring MCP server
and the CLI depend on it. The core must not depend on `maven-model*`.

### Parsing
- StAX (`javax.xml.stream`, part of the JDK) into small immutable records: `RawModel`,
  `RawDependency`, `RawPlugin`, `RawProfile`, `RawParent`. Read only the elements listed in
  scope; ignore everything else. Unknown elements are skipped, not errors.
- DTDs and external entities disabled, same limits as today's `PomInputLimits` (1 MiB per
  document, depth 64, 20,000 elements) enforced while streaming, before building the object graph.
- Inheritable fields when `<project>` omits them: `groupId`, `version` from `<parent>`.
- Keep a source location (model id, element name) on each value so that `managedBy` and
  upgrade-edit provenance remain available. Maven's `InputLocation` is replaced by our own.

### Model build algorithm (per POM, recursive)

Mirror Maven's documented order. Each step is a separate, unit-tested function.

1. **Parse** the raw model. Reject on size/shape limits.
2. **Parent chain**: fetch `<parent>` by coordinates (sideloaded bundle first), build *its*
   effective model first (steps 1-6, recursively), with a cycle check and depth cap.
3. **Profiles**: add the content of `activeByDefault` profiles of this model, only if no other
   profile in the same POM is activated explicitly (Maven's rule). Record a warning for every
   other profile that has an activator.
4. **Inheritance assembly**: child values override parent values. Properties merge with child
   winning. `dependencyManagement` merges by key with child winning. `dependencies` are
   concatenated (parent first) with child winning on key. Plugin management merges by plugin key.
5. **Interpolation** of the model's own strings (groupId, artifactId, type, classifier, version,
   scope, plugin coordinates), using this model's merged properties and `project.*` bound to
   **this** model (P1, P2, P7). Bounded (section 5).
6. **Management injection**: dependencies without an explicit version take the managed version
   by the 4-tuple key (P4).
7. **BOM imports**: for each management entry with `scope=import` and `type=pom`, in document
   order, build that BOM's **own effective model** (steps 1-6, recursively, sharing the visited
   set and counters) and merge its management entries **only where the key is absent** (P3, P5).
   Imports are processed after interpolation and after inheritance of the importer, which is why
   an import's coordinates may use properties.
8. **Result**: effective dependency list plus provenance (EXPLICIT / MANAGED /
   EXPLICIT_OVERRIDE, managing coordinate, losing candidates collected whenever a later import
   offered a different version for an already-present key).

Memoize built models by coordinate within one resolution (the Spring Boot BOM would otherwise be
rebuilt for every import).

### Why not skip step 7's "build the BOM fully"
Taking only the BOM's raw `<dependencyManagement>` and interpolating with the importer's
properties is exactly what produced P1, P2 and P5. Do not optimize this away.

## 4. Behaviors that must be pinned by tests before coding

These are the semantic edges where the previous custom engine failed:

1. `project.version`, `project.groupId` and `parent.version` inside parent, child and imported BOM.
2. A property defined in a parent that references a property only the child defines.
3. Child property overrides a parent property used by a managed version, in the parent's own
   `dependencyManagement`.
4. BOM defines `lib.version=1`, importer defines `lib.version=9`, BOM manages `${lib.version}`: result 1 (P2).
5. Direct management `lib:2` declared after an import that manages `lib:1`: result 2 (P3).
6. Two imports managing the same key: first import wins; the other is reported as a losing candidate.
7. Parent management vs. import: parent management wins over the import.
8. `jar` vs `test-jar` vs classifier entries (P4).
9. `${lib.group}` in a dependency's coordinates (P7).
10. `activeByDefault` profile adds a dependency or property; a second profile with `<activation>` of file/os/jdk/property produces a warning (P8).
11. A BOM that has its own parent, and a BOM that imports another BOM (P5, P6).
12. Cyclic imports and cyclic parents terminate with a warning (P6).
13. A `<project>` with `groupId`/`version` only on `<parent>`.
14. Namespaced and non-namespaced `<project>`, comments, CDATA, entities in values.
15. Unresolvable placeholder: stays as a placeholder, produces a warning, is not treated as a version (P9).
16. Plugins and plugin dependencies, with owner tracked.

## 5. Interpolation (P10)

Not Maven's regex loop; a bounded recursive resolver:

- Syntax `${name}` only. No expression language. Reject nested `${a${b}}` as unsupported.
- Resolve with a stack of names being expanded; a name already on the stack is a cycle: leave it
  unresolved and warn (P10's `a=${a}...` case).
- Cap one value at 16,384 characters and the expansion of one model at a total budget. Check
  **before** appending, so a bomb never allocates its output.
- Lookup order: model properties (merged), then `project.*` / `parent.*` / `pom.*` aliases bound
  to the model being interpolated, then a small fixed allow-list of built-ins. System properties
  and environment variables are never read (server environment must not influence results).

## 6. Security limits (carry over unchanged)

All of this exists today and must be preserved, because the review stated the limits "remain
necessary after adopting an upstream model builder" and the same applies to a custom one:

- Document: 1 MiB chars, depth 64, 20,000 elements, DTD rejected.
- Bundle: 4 MiB total; models per resolution: 256 (P11); sideloaded POMs count.
- Time: 60 s resolution budget checked between operations; interruption reported as a retryable
  timeout, malformed or over-budget input as invalid input (`39f3abe`).
- Never use `<relativePath>`, never follow POM `<repositories>`/`<pluginRepositories>`, never
  evaluate file/os/jdk/property activators (P12). Each is covered today by
  `MavenModelSecurityTest`; port those tests as-is.
- Coordinate validation before URL construction (path separators, `..`, control chars,
  unresolved `${...}`).
- Fetched model count and bytes bounded, HTTP response bodies bounded (4 MiB).

## 7. Test strategy: the oracle

The earlier engine had unit tests that passed while five behaviors were wrong. The fix was an
oracle (the real Maven model builder). Keep it permanently, in test scope only:

1. **Differential test (test scope only).** Keep `maven-model-builder` as a *test* dependency of the
   core module. A test harness resolves each fixture with both implementations and compares the
   effective version, source classification and managing BOM per dependency.
2. **Synthetic corpus**: one fixture per item in section 4.
3. **Real-POM corpus**: a few hundred POMs fetched once from Maven Central and committed or
   cached: Spring Boot starter parent and dependencies BOM, Spring Cloud and Spring AI BOMs,
   Jakarta EE and Jackson BOMs, Quarkus and Micronaut BOMs, Apache parent POMs, commons-*,
   Guava, Netty, Kotlin, plus this repository's own `pom.xml`. Record disagreement rate; target
   zero on the in-scope features, and explained warnings elsewhere.
4. **Property-based/fuzz**: random parent/BOM graphs with shared property names and random
   ordering; compare against the oracle. This is the test that would have caught P2/P3.
5. Port the existing `EffectivePomResolverTest` (46 KB), multi-module, property-override,
   plugin and `MavenModelSecurityTest` suites to run against both resolvers.
6. Native-image smoke test: same fixtures through the native binary.

Exit criterion for replacing Maven in the CLI: differential suite green on the full corpus, with
every remaining difference documented as an intended out-of-scope warning.

## 8. Native-image notes

- No reflection config needed for our own records, which is the main practical gain over
  Maven's model classes (the existing `NativeImageConfiguration` registers getter/resource hints
  for them).
- StAX and `HttpClient` work in native images; verify `XMLInputFactory` provider resolution in
  the native binary early (first spike), because service-loader behavior differs there.
- Expected effect on binary size: roughly 6-8 MB less than a build including
  `maven-model-builder` (estimate; to be measured in the spike).

## 9. Effort and phasing

Estimate: about 800-1,200 lines of production code plus a large fixture set. The test corpus
and differential harness are the larger part of the work, not the resolver.

1. **Spike (1-2 days):** StAX parser + parent chain + properties only; measure native binary
   size and verify StAX works natively. Decide go/no-go on the size gain first.
2. **Harness (2-3 days):** differential test with the real model builder and the synthetic corpus,
   before any more resolver code (the review's own recommended order).
3. **Management + imports (3-4 days):** steps 4-8 against the oracle, one section-4 item at a time.
4. **Plugins, default profiles, provenance, warnings (2 days).**
5. **Limits and security tests (1-2 days):** port `PomInputLimits` and `MavenModelSecurityTest`.
6. **Real-POM corpus and fuzz (2 days):** measure disagreement rate.
7. **Extract `core` module** and wire the CLI.

## 10. Risks and decision points

| Risk | Mitigation |
|---|---|
| Subtle divergence from Maven in rarely used features | Differential tests; unsupported features warn instead of guessing; keep a "this result is partial" flag. |
| Maven changes semantics (Maven 4) | Oracle runs in CI against the pinned Maven version; version-bump PRs show diffs. |
| Maintenance cost of two resolvers | CLI and MCP share one `core` module; MCP can switch to the custom resolver once parity is proven, then the Maven dependency is test-only everywhere. |
| Savings turn out smaller than estimated | Spike measures real size first (step 1). If under about 4 MB, stop and keep Maven. |

Open questions:
1. Should the MCP server also switch to the custom resolver once parity is proven, which would
   cut the JVM jar by roughly 1.2 MB (model-builder, sisu, asm, plexus) as well?
2. Is partial support for explicitly selected profiles (`-P`-style input) needed in the CLI?
3. Does the CLI need the sideloaded multi-module bundle, or only a single POM plus Central?
4. Where should the real-POM corpus live (committed fixtures vs. downloaded and cached in CI)?
