# Jackson dependency analysis: one annotations jar, no shadowing

Date: 2026-11-30. Status: analysis complete, fix proposed. Resolves the
investigation part of issue #1415 ("Distributed JIPipe: ACP not starting").

## Executive summary

The distributed (prepackaged) JIPipe fails to start the ACP client with

```
java.lang.NoSuchMethodError: 'com.fasterxml.jackson.annotation.OptBoolean
  com.fasterxml.jackson.annotation.JsonProperty.isRequired()'
        at tools.jackson.databind.introspect.JacksonAnnotationIntrospector.hasRequiredMarker(...)
```

Root cause, verified end to end:

- The prepackaged package merges two jar sets into one `jars/` directory:
  the Fiji template jars and JIPipe's own dependency jars.
- The Fiji template ships `jackson-annotations-2.18.0.jar`.
- JIPipe ships `jackson-annotations-2.21.jar` (dist-info.json).
- The launcher's classpath glob (`jars/*.jar`) expands alphabetically, so
  `jackson-annotations-2.18.0.jar` is read before
  `jackson-annotations-2.21.jar`. The JVM loads `JsonProperty` from 2.18.0.
- Jackson 3 databind (`tools.jackson.core:jackson-databind:3.1.8`), used by
  the MCP SDK (`mcp-json-jackson3:2.2.0`) and the ACP SDK
  (`acp-json-jackson3:0.81.0`), calls `JsonProperty.isRequired()` returning
  `OptBoolean`. That method does not exist in annotations 2.18.0 (verified
  with `javap`); it was introduced for Jackson 3 support (2.19.2 already
  has it, 2.18.0 does not).
- The ACP client is the first component that serializes a statically
  annotated POJO through Jackson 3, so it is the first to crash. The MCP
  broker still connects because its wire traffic is dynamic JSON
  (maps/nodes), which never runs the annotation introspector's
  `hasRequiredMarker` path.

A minimal reproduction (annotated POJO + databind 3.1.8, annotations
2.18.0 first on the classpath) prints the exact stack trace of the issue;
with only 2.21 on the classpath it serializes fine. The dev environment
never sees this because Maven mediates to a single 2.21 jar.

## Why "which Jackson do we choose" has a clean answer

Jackson 3 deliberately kept two compatibility bridges:

1. The annotations Java package stays `com.fasterxml.jackson.annotation`,
   and the annotations artifact stays `com.fasterxml.jackson.core` for both
   majors. Jackson 3 databind reads annotations 2.x jars.
2. Annotations 2.21 is a strict superset of 2.18 (additive evolution), so
   one 2.21 jar satisfies the Jackson 2 stack and the Jackson 3 stack at
   the same time. The root pom already documents this choice:
   "Jackson 3 (used by the MCP SDK) requires annotations 2.21+; a newer
   annotations jar is a backward-compatible superset for the Jackson 2
   stack."

There is no need to unify the majors. Two databind runtimes can coexist
(they live in disjoint packages: `com.fasterxml.jackson.databind` vs
`tools.jackson.databind`). The only shared surface is the annotation
package, and that surface must be provided by exactly one jar, version 2.21
or newer.

## Runtime inventory (prepackaged package, `jars/` merged)

| Jar | Origin | Needs | Consumers |
| --- | --- | --- | --- |
| `jackson-annotations-2.18.0.jar` | Fiji template | - | shadow source for the annotation package; loses to nothing, wins alphabetically |
| `jackson-annotations-2.21.jar` | JIPipe (dist-info.json) | - | the intended single provider |
| `jackson-core-2.18.0.jar`, `jackson-databind-2.18.0.jar` | Fiji template | annotations 2.x (any) | JIPipe core + plugins (383 files import `com.fasterxml.jackson.*`, 0 import `tools.jackson`), networknt json-schema-validator, json-compare |
| `jackson-dataformat-yaml-2.19.2.jar` | JIPipe | databind/core 2.x | KdbEntryLoader, CreateROCrateRun (RO-Crate) |
| `jackson-datatype-jsr310-2.18.0.jar` | JIPipe + distribution-files plugin-dependencies (duplicate entry) | databind 2.18 | no direct JIPipe usage found (likely vestigial) |
| `jackson-core-3.1.8.jar`, `jackson-databind-3.1.8.jar` (tools.jackson) | JIPipe | annotations >= 2.19 (2.21 chosen) | MCP SDK 2.2.0 (pins exactly 3.1.8), ACP SDK 0.81.0 |
| `ehcache-2.10.6.jar` | Fiji template | - | embeds Jackson classes under `rest-management-private-classpath/`, harmless (private dir prefix, not the classpath root) |

ACP/MCP jar scans: `acp-annotations`, `acp-core`, `acp-json-jackson3`,
`mcp`, `mcp-core`, `mcp-json-jackson3` embed no Jackson classes of their
own. The scanned Fiji template fat-jar suspects (omero-gateway, omero-common,
appose, avatica-core, aws-java-sdk-core, n5, scifio) are clean.

## The chosen version set (the decision this analysis proposes)

1. `com.fasterxml.jackson.core:jackson-annotations` = **2.21, exactly one
   jar in the whole application**. Floor: 2.21 (matches the root pom pin and
   databind 3.1.8's expectations). No other jar may provide
   `com/fasterxml/jackson/annotation/*` at the classpath root.
2. Jackson 2 runtime: databind/core **2.18.0** (pinned in the root pom;
   provided at runtime by the Fiji template). The 2.19.2 dataformat-yaml
   over a 2.18.0 databind is a tolerated minor mismatch.
3. Jackson 3 runtime: `tools.jackson.core` core+databind **3.1.8** (pinned
   in the root pom; mcp-json-jackson3 2.2.0 pins the same version, and the
   ACP SDK consumes it through the same pin). Reactor pinned to 3.9.0-RC1
   as before.

## Why the fix must not rely on ordering again

The failure was pure classpath-order luck encoded in file names: any
template refresh that re-adds an old annotations jar (or any new fat jar
embedding annotation classes at the root) silently re-breaks Jackson 3 at
runtime, in an environment (end user machines) where nobody can debug it.
The MCP trouble of the previous round was the same class of failure. The
durable fix is a structural invariant, not a happy ordering:

1. **Remove the duplicate provider.** Delete
   `jackson-annotations-2.18.0.jar` from all distribution-files templates
   (`linux-x64`, `win-x64`, `macos-arm64`, and the legacy jdk8 variants).
   Jackson 2 databind 2.18.0 runs fine against annotations 2.21 (superset,
   backward compatible). JIPipe's `jackson-annotations-2.21.jar` then is the
   single provider in every package variant. Alternatively replace the
   template jar with `jackson-annotations-2.21.jar` (same file name as
   JIPipe's, so the merge overwrites instead of accumulating).
   **Decision (owner, 2026-11-30): replace, not delete.** The dist template
   snapshot is the version truth for the distribution, so the template itself
   carries 2.21; landed on branch `1415-jackson-annotations-221` in
   jipipe-distribution-files together with the guard below. The follow-up
   unification (template-derived pins in the root pom, parent pom removal) is
   planned in `docs/superpowers/plans/2026-11-30-template-version-truth.md`.
2. **Fail-closed packaging guard.** After the jar merge (step2/step3 in
   jipipe-distribution-files, or as a CI step in jipipe), scan the packaged
   `jars/` for duplicate providers of the shared Jackson packages
   (`com/fasterxml/jackson/annotation/JsonProperty.class`,
   `tools/jackson/databind/ObjectMapper.class`,
   `com/fasterxml/jackson/databind/ObjectMapper.class`) and fail the
   packaging job when more than one jar provides one of them at the
   classpath root. This turns the next occurrence into a red CI job instead
   of a user-reported crash.
3. **Smoke assertion (optional).** The launcher-smoke check in
   jipipe-distribution-files can print the loaded annotations implementation
   version and assert 2.21 while running the packaged launcher headless.

## Safety verification: annotations 2.21 as the single provider

Before replacing the template's 2.18.0 jar with 2.21 everywhere, the
upgrade was verified at five levels. Verdict: safe.

1. **Class level.** Diffing the class sets of jackson-annotations 2.18.0
   and 2.21: zero classes removed, two added (`JsonDeserializeAs`,
   `JsonSerializeAs`, new in 2.20/2.21).
2. **Member level.** Zero removed methods or fields. All differences are
   additions (`JsonProperty.isRequired()`, `JacksonInject.optional()`,
   `JsonFormat.radix()`, `JsonAutoDetect.scalarConstructorVisibility()`,
   plus supporting `Value`-class members and enum constants). Exactly two
   public constructors were reshaped (the `JsonFormat$Value` 5-arg
   Locale/TimeZone variant and `JacksonInject$Value(Object, Boolean)`); a
   constant-pool scan proves no jar in the distribution calls the removed
   descriptors: databind 2.18.0 and 2.19.2 only invoke the no-arg
   `JsonFormat$Value()` constructor, and none of the other consumers
   reference these constructors at all.
3. **Consumer bytecode sweep.** Enumerated every template jar that
   references `com/fasterxml/jackson/annotation` (12 jars: databind
   2.18.0, api/service 0.14.0, avatica-core, aws-java-sdk-core/s3,
   calcite-core, jackson-jq, mbknor-jackson-jsonschema, spring-jms,
   spring-messaging, spring-security-core 4.3.x) plus the dist-info jars
   (dataformat-yaml 2.19.2): 643 member references in total, all resolve
   against 2.21 (the only scanner false positives are `Enum.ordinal()`
   inherited methods).
4. **Behavior parity.** No existing annotation default value changed
   (reflection dump diff: only new members with defaults appear). A
   round-trip test against databind 2.18.0 covering `@JsonTypeInfo` /
   `@JsonSubTypes`, `@JsonIdentityInfo`, `@JsonAnyGetter` /
   `@JsonAnySetter`, `@JsonFormat` (pattern, locale, timezone),
   `@JacksonInject`, `@JsonAlias`, `@JsonInclude`, and `@JsonProperty`
   (access, index, required, defaultValue) plus `@JsonIgnore` produces
   byte-identical output and identical behavior with annotations 2.18.0
   and 2.21.
5. **Design statement.** The jackson-base 3.1.8 pom itself documents that
   Jackson 3 "depends on Jackson 2.x annotations which are Java 8": the
   shared-annotations bridge is the official mechanism, not a hack.

The safety verdict covers the annotations jar only. The Jackson 2
databind/core 2.18.0 runtime and the tolerated dataformat-yaml 2.19.2
minor mismatch stay as they are.

## Deferred minors (noted, not blocking)

- `jackson-datatype-jsr310-2.18.0.jar` has no direct JIPipe consumer; verify
  and drop it (it is also double-listed: dist-info.json and
  distribution-files `plugin-dependencies` ship the same file).
- The CI Maven repo cache (`jipipe-distribution-files/scripts/maven-dependencies`)
  contains annotations 2.18.0/2.18.3/2.19.2 but neither 2.21 nor any
  `tools.jackson` artifact, so packaging downloads those at build time.
  Refresh the cache for reproducible/offline-safe packaging.
- `jackson-dataformat-yaml` 2.19.2 vs databind 2.18.0: align to one 2.x
  line the next time the Fiji template snapshot is refreshed.

## Verification of the root cause (evidence log)

- `javap` on annotations 2.18.0: only `boolean required()`; on 2.19.2 and
  2.21: `OptBoolean isRequired()` present.
- Minimal repro with the exact jar set reproduces the issue's stack trace
  byte for byte; swapping the jar order (2.21 first) serializes fine.
- Template jar scan (620 jars, linux-x64): only
  `jackson-annotations-2.18.0.jar` (and ehcache's private copy) provide
  `com/fasterxml/jackson/annotation/JsonProperty`.
- Classpath composition: jaunch `fiji.toml` `jvm.classpath` =
  `${app-dir}/jars/*.jar`, `${app-dir}/jars/*/*.jar`, then plugins globs.
