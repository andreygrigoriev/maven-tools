---
name: maven-pom-resolve
description: Maven and JVM dependency intelligence through the native `maven-tools` CLI. Resolves the effective dependency versions of local pom.xml files (parents, imported BOMs such as Spring Boot, properties, dependencyManagement), finds the latest version of any Maven Central artifact, checks that a version exists, plans POM upgrades, scans direct and transitive dependencies for CVEs, and reports release age, license and project health and library docs. Use it whenever the user wants the latest version of a Java, Kotlin or Scala library, adds a dependency (look the version up instead of recalling it), asks which version their build really gets or why, upgrades dependencies, Spring Boot or a BOM, or asks whether dependencies are vulnerable, outdated, abandoned or license-compatible. Also for Gradle, SBT and Mill version, CVE and docs questions. Prefer it to guessing versions or reading POMs by hand.
compatibility: macOS, Linux (bash) and Windows (PowerShell or Git Bash), with network access to Maven Central. On first use, downloads the maven-tools binary from GitHub releases unless it is already installed.
---

# Maven dependency intelligence with `maven-tools`

`maven-tools` is a small native binary (from the `cli` module of maven-tools) with two
jobs:

1. **POM resolution** (`resolve`, `resolve-all`, `upgrades`): what Maven would compute
   for the declared dependencies of local POMs.
2. **Dependency intelligence** (`latest`, `exists`, `compare`, `age`, `releases`,
   `health`, `vulns`, `docs`): facts from Maven Central, OSV.dev, deps.dev and
   Context7. These work for any JVM build tool, since they take coordinates.

Your training data has stale version numbers. Whenever you are about to write a version
into a build file or recommend one, look it up with `latest` instead of recalling it.

POM resolution computes:
- parent chains, with child-wins inheritance;
- `activeByDefault` profiles;
- property interpolation, including `${project.version}` in parents;
- BOM imports, where direct management wins and the first import wins;
- dependency management.

It fetches parents and BOMs from Maven Central (or `--repo`) and starts in milliseconds.
Use it instead of reading POMs by hand: inherited versions are routinely three files
and two BOMs away from the `pom.xml` you are looking at.

## Running it

Always go through the bundled launcher, `scripts/maven-tools.sh` in this skill's folder.
It finds the native binary (`$MAVEN_TOOLS_BIN`, `maven-tools` on PATH, a maven-tools
checkout or release) and adds a POM cache at `~/.cache/maven-tools`. When none is
installed, the first run downloads the release binary for this OS and CPU from GitHub,
verifies its checksum and reuses it afterwards; the one-time message on stderr about it is
expected. Resolve the skill folder to an absolute path first, because the shell's working
directory is usually the user's project:

```bash
L=<this skill's directory>/scripts/maven-tools.sh
$L --which                               # check which executable will run
$L resolve --json path/to/pom.xml        # one POM
$L resolve-all --json pom.xml mod-a/pom.xml mod-b/pom.xml   # multi-module
$L latest --json com.fasterxml.jackson.core:jackson-databind org.slf4j:slf4j-api
$L upgrades --json path/to/pom.xml       # upgrade plan with CVE scan
```

On Windows, use `scripts\maven-tools.ps1` from PowerShell
(`& "<skill dir>\scripts\maven-tools.ps1" latest --json G:A`), or the `.sh` launcher from
Git Bash. Both take the same arguments.

If the launcher exits 127, there's no binary and the download failed or was turned off
(`MAVEN_TOOLS_NO_DOWNLOAD=1`, no network, a sandbox). Show the user the install
commands it printed, and mention that a sandboxed agent may need network access to
github.com and repo.maven.apache.org. Don't fall back to guessing versions from the XML
without telling them.

### Choosing the command

- **Single-module project, or one module's question:** use `resolve`. When the module's
  parent is a local file in the same repo (an unreleased `-SNAPSHOT` parent, or the
  reactor root), pass it with `--sideload ../pom.xml`. Otherwise resolution can't fetch
  the parent and reports a warning instead of versions.
- **Multi-module project:** use `resolve-all` and pass *every* module POM. Each POM can
  see the others, so sibling parents and in-repo BOMs resolve. Find them with
  `find . -name pom.xml -not -path '*/target/*' -not -path '*/node_modules/*'`.
  `resolve-all` reports a failing POM in place and continues with the others; the
  exit code is then 1.
- **No network, or a private repository:**
  - Use `--repo https://nexus.example/repository/maven-public/` for the user's mirror.
    The tool doesn't read `settings.xml`, so ask for the URL if Central is wrong for
    them.
  - Use `--offline --cache-dir ~/.m2/repository` to work only from the local Maven
    repository. Only use `~/.m2/repository` together with `--offline`, so the tool
    never writes into it.

Use `--json` whenever you'll interpret the result yourself. Use the default text output
only when the user wants to see the tool's output directly.

### Summarizing many modules

For more than a couple of POMs, pipe the JSON through the summarizer instead of reading
it raw:

```bash
$L resolve-all --json $(find . -name pom.xml -not -path '*/target/*') \
  | python3 <skill dir>/scripts/summarize.py [groupId:artifactId-or-substring]
```

It lists:
- versions that differ between modules;
- explicit overrides of managed versions;
- competing BOM versions;
- properties pinned in a child;
- failed POMs and warnings.

Pass a substring such as `jackson-databind` to focus on one library.

## Dependency intelligence

Coordinates are `groupId:artifactId` or `groupId:artifactId:version`. Most commands take
several at once, and run them concurrently, so batch them into one call. `compare`,
`health` and `vulns` also accept `--pom path/to/pom.xml` instead of coordinates: they
then use the POM's dependencies at their effective (BOM-managed) versions. All of them
need network access.

| Question | Command |
|---|---|
| Latest version to add or bump to | `latest G:A...` (`--stability stable` for stable only) |
| Does version X exist? | `exists G:A:V...` |
| What updates do these versions have, and are they vulnerable? | `compare G:A:V... \| --pom POM` |
| What should I change in this pom.xml? | `upgrades POM` (`--mode all` to include majors, `--min-release-age 7` for a cooldown) |
| Known CVEs, including transitive ones | `vulns G:A:V... \| --pom POM` |
| Is this library maintained? | `age G:A...`, `releases G:A` |
| Overall dependency audit | `health G:A[:V]... \| --pom POM` (scores freshness, maintenance, CVEs, licenses) |
| How do I migrate / use this library? | `docs search NAME`, then `docs get /org/project --query "..."` |

How to read them:

- **`latest`**: `latest` follows `--stability` (default: newest stable, else newest
  pre-release). `latestRc`, `latestMilestone`, `latestBeta` and `latestAlpha` appear
  only when newer than the latest stable. When `note` says versions span platform
  variants (Guava's `-jre`/`-android`), pick the variant the project already uses, or run
  `compare` with the current version, which keeps the variant. A `relocation` means the
  artifact moved: recommend the new coordinates.
- **`compare`**: `updateType` is major, minor, patch or none. With `--stability stable`,
  a major update also gets `sameMajorStableFallback`, the newest version without
  breaking changes. `security.fixedInVersion` is the lowest compatible version OSV
  confirms clean. It can be lower than `latestVersion`, and is the conservative fix.
- **`upgrades`**: `deterministicActions` are safe edits. Each has `kind`
  (`explicit_bump`, `bom_bump` for a parent or BOM import, `managed_decl_bump`,
  `plugin_bump`, `plugin_dep_bump`) and `editTarget`/`propertyName`, which say whether
  to edit the version element or a property. `needsAttention` lists what needs a
  decision:
  - `vulnerable`: no action fixes it (often a BOM-managed version; bump the BOM, or
    pin a property);
  - `major_available`;
  - `conflict`: competing BOMs;
  - `explicit_override`: a version written over a managed one;
  - `property_override`: a child pins a parent's property;
  - `relocated`.

  Apply the actions, rerun `resolve` to confirm the effective versions, and present the
  `needsAttention` entries as choices for the user.
- **`vulns`**: `findings` carry `introducedBy[].path`, the chain from the direct
  dependency to the vulnerable one. Fix a transitive finding by upgrading the direct
  dependency (or the BOM) that pulls it in, or by managing the transitive version in
  `dependencyManagement`. deps.dev resolves each dependency on its own, without the
  project's BOMs, so confirm findings with `mvn dependency:tree` before claiming the
  project ships them (the output says so in `warnings`).
- **`age` / `releases` / `health`**: `ageClassification` is fresh (≤30 days), current
  (≤180), aging (≤2 years) or stale. `maintenanceLevel` and `healthScore` (0–100) come
  from release history, CVEs and licenses. Strong-copyleft licenses (GPL, AGPL) are
  flagged under `licenseFindings`; mention them when the project might be distributed.
- **`docsQuery`**: present on upgrade and stale results. Pass it to `docs get` to fetch
  the migration guide before making a major upgrade.
- **Security `status`**: `UNKNOWN` means the scan failed, not that the version is
  clean. Say so rather than reporting no vulnerabilities.

Exit codes are the same as for resolution. A `not_found` or `error` result gives exit 1;
results for the other coordinates are still printed.

## Reading the resolution result

Each result (`resolve` prints one object; `resolve-all` prints an array) has these fields.

**`dependencies[]`**: one entry per declared dependency, with its `effectiveVersion` and a
`source`:
- `EXPLICIT`: the version is written on the dependency in this POM.
- `MANAGED`: the version comes from `managedBy`, a parent or BOM coordinate. This is
  the normal Spring Boot case.
- `EXPLICIT_OVERRIDE`: written in this POM *and* managed elsewhere to a different
  version. These are worth pointing out, because they silently diverge from the BOM.
- `conflicts[]`: other managed versions that lost (for example a second BOM). Explain
  which one won and why: direct management beats imports, and the first import wins.
- `directlyEditable`: whether this POM's own text holds the version.

**`parentChain`, `rootImportedBoms`**: the ancestry and the BOMs this POM imports itself.

**`rootManagedDeclarations[]`, `rootPluginDeclarations[]`,
`rootPluginDependencyDeclarations[]`**: the versions this POM declares. When
`propertyName` is set, the edit target is that `<properties>` entry, not the version
element.

**`propertyOverrides[]`**: a child POM pins a property its parent also defines. This is
a common reason for "why isn't the Boot upgrade picking up X".

**`warnings[]`**: anything resolution couldn't do. Typical causes:
- a parent or BOM that can't be fetched (a private repo, or a missing `--sideload`);
- a profile with JDK, OS, property or file activation, which isn't evaluated;
- an unresolved `${…}`;
- a property cycle.

Relay warnings that affect the user's question; an unresolved parent makes every
managed version suspect.

Exit codes: 0 ok, 1 a POM failed (invalid XML, budget, timeout), 2 usage error.

## Answering well

- Lead with the answer: the version, and the file plus element that determines it. For
  example: "jackson-databind is 2.19.4, managed by spring-boot-dependencies:3.5.6
  through your parent; to change it, set `<jackson-bom.version>` in your root POM
  rather than adding a version to the dependency."
- When the user wants to change a version, find the right edit point:
  - a `propertyName` in this POM;
  - otherwise the BOM import or parent version;
  - only as a last resort, an explicit version, which becomes an `EXPLICIT_OVERRIDE`.
  After editing, rerun the tool to confirm the new effective version, because the
  first edit is often shadowed by another management entry.
- To preview a BOM or parent upgrade, copy the POM to a temp file, change the version
  there, resolve both, and compare the two `dependencies` lists. Don't modify the
  user's file just to preview.

## Limits (say so when they matter)

- `resolve` covers declared dependencies only, not the transitive graph. `vulns` covers
  transitive dependencies, but through deps.dev's per-dependency resolution. For
  "what ends up on my classpath", use `mvn dependency:tree`.
- Only `activeByDefault` profiles apply; there is no `-P`. If the answer hinges on a
  profile, say so, or temporarily mark the profile `activeByDefault` in a copy.
- `settings.xml`, mirrors, credentials and POM-declared `<repositories>` aren't read.
  Use `--repo` or `--offline`.
- POM resolution reads Maven POM XML only. For Gradle, SBT or Mill, use the
  coordinate-based commands with the versions from the build file.
- Context7 allows few anonymous requests. If `docs` reports a rate limit, tell the
  user they can set `CONTEXT7_API_KEY`.
