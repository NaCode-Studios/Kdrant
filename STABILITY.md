# Stability & versioning

This document is the written stability contract for Kdrant: what "stable" means, what changes are
allowed in which releases, and what a major bump costs you. It complements the [board](https://github.com/orgs/NaCode-Studios/projects/4) (where the
project is going) and the [CHANGELOG](CHANGELOG.md) (what has already shipped).

## Semantic Versioning

Kdrant follows [Semantic Versioning 2.0.0](https://semver.org). Given `MAJOR.MINOR.PATCH`:

- **MAJOR**: incompatible public-API changes.
- **MINOR**: backwards-compatible additions (new operations, new optional parameters, new overloads).
- **PATCH**: backwards-compatible bug fixes.

### What counts as "public API"

The public API is exactly what the [binary-compatibility-validator](https://github.com/Kotlin/binary-compatibility-validator)
tracks in the committed dump files: a `*.api` file per module for the JVM, and from `2.2.0` a
`*.klib.api` beside it for every module that publishes native targets. The gRPC module's generated
protobuf and stub classes are excluded, because their surface is Qdrant's to change and not ours to
promise. Every public and protected symbol is in those dumps; `./gradlew apiCheck` fails the build on
any untracked change, so API breakage is never silent. Anything not in them, meaning `internal`
declarations and symbols annotated `@InternalKdrantApi`, is not public API and may change at any time.

The klib dump exists because the JVM one was a statement about a single target. A change to a
`commonMain` declaration that only Kotlin/Native can see used to produce no diff at all: an `expect`
gaining a parameter, an `actual` narrowing something, a declaration moving from `commonMain` into
`jvmMain` and quietly disappearing from every other artifact. For a consumer on `iosArm64` this
sentence was, until `2.2.0`, a promise about a file that did not describe their artifact.

The **wire behaviour** of an engine (the requests it sends and the responses it parses) is also part of
the contract: a change that alters what goes on the wire for an existing operation is treated as a
breaking change unless it is a bug fix bringing Kdrant in line with Qdrant's documented API. Contract
tests validate every request body the REST engine builds against Qdrant's own OpenAPI document, pinned
to the version the CI matrix runs against, and a shared behavioural suite runs both engines against a
real Qdrant, so a wire change is a failing build rather than a silent difference. From `2.1.0` that
suite also runs from a Linux and a macOS native binary, because an engine that has only ever been
exercised from a JVM has been shown to link rather than to work.

The two engines are held to the same behaviour, with one stated exception. Qdrant serves these operations
over HTTP only:

- `telemetry`, `metrics`, `optimizations`, `listIssues`, `clearIssues`, `quotas` and `updateQuotas`;
- `clusterStatus`, `clusterTelemetry`, `removePeer`, `recoverRaftState`, `sharedIndexing` and
  `setSharedIndexing`;
- `recoverSnapshot`, `uploadSnapshot`, `downloadSnapshot` and `downloadStorageSnapshot`;
- `createShardSnapshot`, `listShardSnapshots`, `deleteShardSnapshot`, `recoverShardSnapshot`,
  `uploadShardSnapshot` and `downloadShardSnapshot`.

On the gRPC engine each throws an `UnsupportedOperationException` naming itself and naming REST. That list
is part of this contract: an operation leaving it is an additive change, and an operation that exists on
both engines joining it would be a breaking one.

What `kdrant-ksp` writes into your build is covered too: the `Keys` object of a `@TypedPayload` class, the names
and types of its properties, and `indexes()`. They follow from your class alone, so a minor does not rename
them or drop one. The text of the generated file around them may change.

`kdrant-inmemory` is held to the same contract suite and is not an engine. What it does not do it refuses
with a `NotInMemoryException`, and a minor may take a feature off that list and not add one.

### What may still change in a minor

Two Kotlin details are additive to `apiCheck` but not binary-compatible for every caller, and it is
better to say so than to discover it later.

`QdrantClient` and `QdrantTransport` are interfaces you call, not interfaces you implement. Kdrant
adds operations to both as Qdrant grows, and a new member on a Kotlin interface breaks a class that
implemented it against an older jar. If you need a decorator, delegate to the interface (`by transport`)
so the compiler tells you what a new release added; if you need a stub in a test, generate it. A
third-party wire engine is a supported use of `QdrantTransport`, but it is a use that recompiles against
each minor.

Adding a field to a public `data class` changes its generated `copy` and `componentN`. New response
fields arrive as Qdrant returns more, and while the constructor keeps its defaults and source keeps
compiling, code that called `copy()` against an older jar needs recompiling. Kdrant does not add fields
gratuitously and each one is listed in the [CHANGELOG](CHANGELOG.md), but a minor upgrade is a
recompile, not a jar swap.

The same holds for a new optional parameter on a public constructor, and `KdrantConfig` is the one it
happens to: a defaulted parameter appended to it is source-additive and changes the constructor
signature Kotlin emits, so code that called the constructor positionally against an older jar needs
recompiling. The configuration DSL, `Kdrant(host, port) { ... }`, which is the documented way in, is
unaffected, and that is why the parameter goes on the end rather than beside the one it belongs with.

### Where a memory tier and an `on_disk` flag disagree

Qdrant 1.19 replaced several independent placement flags with one setting. `memory` takes `cold`,
`cached` or `pinned`, and it appears on vector parameters, on the HNSW config, on every payload index
parameter, on the quantization configs and, as `payload.memory`, on the collection. The flags it
replaces are still accepted: `onDisk` in those first three places, `alwaysRam` on quantization, and
`onDiskPayload` on the collection.

**A caller who sets both gets the tier.** That is Qdrant's rule rather than this client's, it holds on
both engines, and it is stated on every `memory` property so the answer is where the question is asked.
The mapping is `onDisk = true` to `cold` and `onDisk = false` to whatever the server's default for that
component is, which is why the two are not quite aliases: `cold`, `cached` and `pinned` distinguish
three cases where a boolean has two.

Kdrant keeps the older properties. Qdrant marks them deprecated rather than removed, a collection
created with them still works, and removing them here would break callers to no purpose while the
server still reads them. They will be deprecated in this client when Qdrant schedules their removal,
and removed in a major, never before.

### What the `2.x` promise means per artifact type

A klib is not a jar, and a promise that does not say so is a promise a consumer on `linuxX64` cannot
check. The rules below are what a minor may do to each kind of artifact this repository publishes.

| Artifact | A minor may | A minor may not |
| --- | --- | --- |
| JVM jars (`kdrant-core-jvm`, both engines, the adapters) | add declarations; add a defaulted parameter to a public constructor or function, which is source-compatible and needs a recompile; add a field to a public `data class`, with the same caveat | remove or rename a declaration; change a return type or a parameter type; move a declaration between packages |
| klibs (`kdrant-core`, `kdrant-transport-rest`, `kdrant-migrate`, `kdrant-inmemory`, per native target) | add declarations to every target at once; add a target | remove a declaration from any target it already had, including where the JVM keeps it; narrow a declaration to fewer targets; drop a target |
| The BOM | add a module; move a version forward | remove a module already listed |
| The CLI binaries | change flags additively; add a subcommand | remove a subcommand or a flag without a deprecation in a prior minor |

Three things about the klib row are worth stating rather than leaving to be discovered.

**Narrowing counts as a removal.** A declaration that exists on eight targets and is changed to exist
on seven has been removed for whoever was on the eighth, and the merged dump shows exactly that: the
target annotation on the line changes. `apiCheck` fails on it, which is the point of the file being
merged rather than one dump per target.

**The Kotlin compiler participates.** Kotlin/Native's binary compatibility is not the JVM's, and a
klib is linked against the compiler version that produced it. Kdrant does not promise that a klib built
by one Kotlin version links against a consumer built by an older one; that is Kotlin's guarantee to
make, not this project's. What is promised is that a Kotlin toolchain upgrade inside a `2.x` minor is
recorded in the [CHANGELOG](CHANGELOG.md) under `Internal`, so an upgrade that forces a rebuild is
never a surprise.

**A Qdrant change that forces a signature change is still a break.** If Qdrant alters an existing
endpoint in a way that cannot be carried additively, Kdrant does not quietly change the signature in a
minor. The old shape stays and is deprecated, the new one arrives beside it, and the removal waits for
the next major, on the same policy as everything else here.

## The guarantee

Within a major version:

- **No breaking public-API change without a major bump.** Source and binary compatibility are maintained
  across a major version, for jars and for klibs, on the terms above.
- **Deprecation policy.** An API is deprecated with `@Deprecated` (with a `ReplaceWith` where possible) for
  at least one minor release before removal, and removal happens only in a major release.
- **Coroutine contract.** Every operation stays a `suspend` function or a `Flow`; cancellation is cooperative
  and `CancellationException` is always propagated.
- **Wire compatibility.** Kdrant tracks Qdrant's stable API; new Qdrant features arrive as additive
  minor releases.

## Upgrading from `2.3`

`2.4.0` is a minor, and a recompile rather than a jar swap like the ones before it.
`git diff v2.3.0 v2.4.0 -- '*/api/*.api'` removes 312 lines and no operation:

| What | Why | Lines |
| --- | --- | --- |
| 37 model classes, their constructors and generated `copy` | each gained defaulted properties on the end: the settings a collection can be created with and read back, the options of an index and of a search | 212 |
| `metrics`, `telemetry`, `recoverSnapshot`, `recoverShardSnapshot`, `updateQuotas`, `createShardKey` and `searchGroups` on the client and the engines, and `lookupFrom` in the search builders | each gained defaulted parameters | 41 |
| Serializer internals | generated by kotlinx-serialization, and not callable | 15 |
| Lines that moved within a file | the same declaration, elsewhere in the dump | 44 |

**One spelling stops compiling.** `searchGroups` takes `withLookup` before its block. A block written after
the parentheses, which is how the documentation writes it, is unaffected. One passed inside them by position
needs its name: `configure = block`.

**Four behaviours changed, and none of them is in a dump.**

- A missing point, and a missing snapshot, raise `InvalidRequest` and no longer `CollectionNotFound`. Qdrant
  answers 404 to all three. Code that caught `CollectionNotFound` around a query by point id has to catch
  the other.
- A write made with `wait = true` that the server could not apply in time throws `Timeout`. It used to
  return as if it had been applied. The write is queued and will be applied, so it need not be sent again.
- A delete by a filter that is empty one level down, and a name that is `.` or `..`, are refused before
  anything is sent.
- The REST engine on the JVM is Ktor's OkHttp and no longer its CIO. A `configureClient` that set options of
  `CIOEngineConfig` has to set those of `OkHttpConfig`. An Android application that already used the JVM
  artifact has to compile against API 37, and to allow the host of an `http://` Qdrant in its network security
  configuration.

A value this client does not know, in a collection a newer Qdrant created, now reads as `UNKNOWN`. A `when`
with no `else` needs a branch for it over `Distance`, `VectorDatatype`, `Memory`, `Modifier`, `Tokenizer`,
`MultiVectorComparator`, `CompressionRatio` and `TurboQuantBitSize`.

## Upgrading from `2.2`

`2.3.0` is a minor and every `2.2.0` call site compiles unchanged. It is a recompile rather than a jar
swap, and the reason is the one this policy already names rather than a new one.

`git diff v2.2.0 v2.3.0 -- '*/api/*.api'` removes 132 lines, in two groups:

| What | Why | Lines |
| --- | --- | --- |
| Nineteen data classes, their constructors and generated `copy` | each gained a defaulted property: memory tiers on the vector, HNSW and payload-index parameters, `enableHnsw` on all eight index types, `payload` on the collection, `routeAffinity` on the read requests, `quantization` and `idf` on the search parameters | 114 |
| `count` and `retrieve` on `QdrantClient`, `QdrantTransport` and the gRPC engine | both gained `routeAffinity`, a defaulted parameter on the end | 18 |

Nothing was renamed and nothing was removed. `payload` on `CreateCollectionRequest` was appended rather
than placed beside the `onDiskPayload` it overrides, which would have read better and would have shifted
every `componentN` after it: a destructuring or a positional `copy()` compiled against `2.2.0` would then
have resolved to the wrong field. A property added to the end of a data class costs a recompile; one added
to the middle costs more than that.

**Two public properties are deprecated and still work.** `StrictModeConfig.maxDiskUsagePercent` and
`maxResidentMemoryPercent` are replaced by the cluster quota API that
[`quotas`][dev.kdrant.QdrantClient.quotas] reads, for the reasons in
[the memory-tier section](#where-a-memory-tier-and-an-on_disk-flag-disagree) and in the changelog. They go
in `3.0`.

**One thing is not in any dump and is worth knowing before relying on it.** Relevance feedback does not
return the points it was given feedback on. That suits the loop it belongs in, where the judged results
have already been shown, and it is not what "rerank" suggests.

## Upgrading from `2.1`

`2.2.0` is a minor and every `2.1.0` call site compiles unchanged. Two things are worth knowing before
swapping the jar rather than rebuilding.

**Twelve lines were removed from the API dumps**, and none of them is a capability going away. Running
`git diff v2.1.0 v2.2.0 -- '*/api/*.api' | grep '^-' | grep -v '^---'` prints all of them, and they fall
into three groups:

| What | Why | Lines |
| --- | --- | --- |
| `KdrantConfig`'s synthetic constructors | it gained `trustAnchors`, a defaulted parameter on the end | 2 |
| `CreateCollectionRequest` and `UpdateCollectionRequest`, their constructors and generated `copy` | both gained `strictModeConfig`, a defaulted property | 8 |
| `KdrantException.Forbidden` | it became `open`, so `ReadOnly` can extend it, and its no-argument constructor is now a secondary one | 2 |

The first two are the cases [above](#what-may-still-change-in-a-minor) rather than new ones: appending a
defaulted parameter is source-compatible and changes the signature Kotlin emits, so code compiled
against `2.1.0` needs recompiling rather than a jar swap. The third is a widening: a class that could
not be extended now can be, which breaks nothing and is what lets a read-only node arrive as its own
exception while an existing `catch (e: KdrantException.Forbidden)` keeps catching it.

**One behavioural change is not in any dump.** `kdrant-micrometer`'s `operation` tag stops being a route
template such as `/collections/{collection}/points/query` and becomes the operation, `query`, and the
`method` and `status` tags are gone because neither exists on a gRPC call. Dashboards built on the old
values need editing. The Ktor plugin that produced them still works and is deprecated, with the
replacement in the message; it goes in `3.0`.

## Upgrading from `2.0`

`2.1.0` is a minor and every `2.0.0` call site compiles unchanged. Two things are worth knowing before
the jar is swapped rather than the build re-run.

`kdrant-transport-rest` is Kotlin Multiplatform now, so its JVM classes are published as
`kdrant-transport-rest-jvm` and the plain coordinate carries Gradle module metadata. This is the move
`kdrant-core` made at `2.0.0`, with the same consequence: a Gradle build reads the metadata and changes
only the version number, and a Maven build naming `kdrant-transport-rest` gets no classes and has to
name `kdrant-transport-rest-jvm`. The gRPC engine and the framework adapters are JVM-only and are
unaffected.

Three signatures changed shape. `Kdrant(...)` and `KdrantGrpc(...)` gained `decorateTransport`, and
`KdrantConfig` gained `bearerToken`. All three parameters are optional and every `2.0.0` call site
compiles unchanged, but a default parameter changes the signature Kotlin emits, so an application
compiled against `2.0.0` that swaps in the `2.1.0` jar without rebuilding will not find them. That is
the case [above](#what-may-still-change-in-a-minor), and it now reaches the entry point rather than a
data class, which is worth stating plainly: `2.1.0` is a rebuild, not a jar swap. Running
`git diff v2.0.0 v2.1.0 -- '*/api/*.api'` shows the seven removed lines and nothing else removed.

Two behaviours changed without any API changing. HTTP 403 and gRPC `PERMISSION_DENIED` now raise
`KdrantException.Forbidden` rather than `Unauthorized`; `Forbidden` is a subclass, so an existing
`catch` still catches it and a `when` over the hierarchy stays exhaustive, but a `when` that branched
on `Unauthorized` to mean "check the API key" now also sees a scoped token being refused. And a
credential is no longer rejected over plaintext HTTP when the host is a loopback address, which only
accepts configurations that were previously refused.

## Upgrading from `1.x`

`2.0.0` breaks two things, and source compatibility is not one of them: every `1.x` call site compiles
unchanged.

The first is where `kdrant-core`'s JVM classes are published. The module is Kotlin Multiplatform now, so its own
coordinate carries Gradle module metadata and the classes live in `kdrant-core-jvm`. Gradle reads that
metadata and resolves the variant, so a Gradle build changes nothing but the version number. Maven does
not read it, so a Maven build naming `kdrant-core` gets no classes and must move to `kdrant-core-jvm`.
Depending on `kdrant-transport-rest` or `kdrant-transport-grpc`, which is what the README recommends, is
unaffected either way.

The second is that `ScrollRequest` and `SearchRequest` gained a `shardKey` parameter. That is the case
[above](#what-may-still-change-in-a-minor) arriving for real: the constructor keeps its defaults and
source keeps compiling, but the generated `copy` and `componentN` changed, so code that called `copy()`
on either type against a `1.x` jar has to be recompiled. Nothing else in the `*.api` dump was removed.

The multiplatform migration itself changed no public API. The dump is identical either side of it,
which is worth stating because it is the part that sounds like it should have broken something. What
broke is the two lines above.

The rest of `2.0.0` is additive: the gRPC engine is a module you do not have yet, and cluster support,
formula and MMR reranking, shard-scope snapshots and the Koog module are new operations.

## Java interoperability

Kdrant is Kotlin-first: the public API is `suspend` functions and `Flow`s, and there is no
`CompletableFuture` facade over them. Mirroring every operation into a second, future-returning API is a
large surface to maintain for an audience Kdrant is not optimised for.

Java can still use it, through the two bridges kotlinx-coroutines ships: `future`, which turns a call into
a `CompletableFuture`, and `runBlocking`, which waits for it. [`example-java`](example-java/) is a
Java-only module that opens a client, creates a collection, upserts, searches and scrolls through both,
and CI runs it against a real Qdrant. `future` was published as `kotlinx-coroutines-jdk8` for years and is
part of `kotlinx-coroutines-core` now, so that is the one dependency to add.

This is what does not carry over:

- **Anything that takes a `kotlin.time.Duration`.** Kotlin compiles such a function under a name with a
  hyphen in it, which Java cannot write. That covers the `Kdrant(...)` factory, so `KdrantJava.connect`
  opens the client instead. It also covers `ingest(...)`, the timeouts and the retry delays, and those have
  no Java spelling: a project that needs other timeouts opens the client from one Kotlin function.
- **Default arguments.** Java passes every parameter, so `upsert` is given its `wait` and `scroll` its page
  size.
- **`searchAs<T>` and `payloadAs<T>`.** They are inlined into the Kotlin that calls them, and Java reads
  the payload as a `JsonObject`.
- **Builder blocks without a return value.** A Java lambda has to return `Unit.INSTANCE`; the example
  wraps that in one helper.
- **`close()` without a checked exception.** It is `AutoCloseable`'s, so try-with-resources makes the
  caller handle `Exception`.

A failure arrives as the same `KdrantException`. Out of `runBlocking` it is thrown as itself, unchecked.
Out of a future it is the cause of the `ExecutionException`.

A dedicated `kdrant-jdk` facade stays an option if there is demand for one. It would be additive and would
not change the Kotlin API.

## Android

The JVM artifact is the Android one, and there is no `androidTarget()`. Gradle picks it for an Android
application that names the ordinary coordinate, and [`example-android`](example-android/) shows that it runs:
a release build, shrunk by R8 in full mode with no rules of its own, against a real Qdrant on an emulator at
API 24 and at a current level, on every push.

A separate artifact would hold the same classes. Kdrant calls nothing of Android's, and the keep rules a
serializer needs come with `kotlinx-serialization`. It would cost everybody who builds Kdrant an Android
SDK, and tie each release to a version of the Android Gradle Plugin. What would change the answer is
something to put in it: rules of Kdrant's own, or an engine that only exists there.

API 24 is a floor in the sense of [the guarantee](#the-guarantee): raising it takes a major. It is the oldest
level the example runs at. `kdrant-migrate`, whose checkpoint file needs `java.nio.file`, starts at API 26.
The gRPC engine is not tried on Android and nothing is promised for it.
