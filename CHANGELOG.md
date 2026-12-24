# Changelog

All notable changes to this project are documented in this file. The format is based on
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project adheres to
[Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

### Internal

- **The Android check gets to its end when the device rebuilds the screen.** The example cancelled its own work
  each time that happened, and an emulator that has just started does it by itself. The check now changes the
  font size while it runs.
- **Dependabot leaves Kotlin 2.5 alone in the Android example too.** That build takes its Kotlin from the
  library's catalog, so the update would have changed the whole library.

## [2.4.0] - 2026-12-24

Qdrant 1.20 and 1.21, everything that was missing before them, and a check that fails the build when the
next version adds something this client does not name. Beside that, the tools for questions a caller could
only answer by finding out in production: whether a filter has an index behind it, how much an index
misses, and whether a collection is still what somebody declared.

Every `2.3.0` call site keeps compiling, with one spelling excepted, and it is a recompile rather than a
jar swap. [STABILITY.md](STABILITY.md#upgrading-from-23) has both, and the behaviour that changed.

### Added

- **Search by words, with no vector and no model** (M89). A text index created with
  `scoring = TextScoring.BM25` ranks points through `queryText(text, field)`. For fusing keywords with a
  dense search, `queryBm25` and `bm25(...)` have Qdrant build the sparse vector itself, which needs no
  inference provider either. Qdrant 1.20 and later for the first.
- **The rest of Qdrant 1.20 and 1.21** (M89, M90). The table in the
  [README](README.md#qdrant-versions) says which server has which.
  - Indexes and storage: payload indexes over the elements of an array (`nested`), the `code` tokenizer,
    `turbo8`, `turbo16` and `bits8` storage, the memory tier of the id tracker, and `indexingAlgorithm`,
    `indexingEffort` and `rescoringStrategy`, set at creation or later.
  - Searches: `matchSubstring`, a weight per source in `dbsf(weights)`, `maxSparseDims`, and
    `withPrefetchScores`, which says what each prefetch gave a fused hit. In `searchBatchOutcomes` one
    search that fails leaves the others their results.
  - The server: `requireTenantFilter` in strict mode, and `sharedIndexing()` with its setter.
- **Conditions and guarantees on a request** (M91). An upsert or a vector update can carry a filter that
  decides which points it may change, and an upsert can insert only or update only. `withOptions` returns
  a view of the client whose calls carry a timeout, a read consistency, a write ordering or a shard key.
  The timeout is told to the server too.
- **Collections with every setting, both ways** (M92). `createCollection` and `updateCollection` take each
  setting Qdrant has, metadata, WAL and sharding method included, and `getCollection` reads the same ones
  back. `createNamedVector` and `deleteNamedVector` change the vectors of a collection that exists.
- **Administering a cluster** (M93). `clusterStatus`, `clusterTelemetry`, `removePeer`, `recoverRaftState`,
  `listShardKeys`, `optimizations`, `serverVersion`, and the cluster operations that restart a transfer,
  replicate points and reshard. Qdrant's open source build refuses the last one.
- **The filters no index serves** (M83). `indexGaps` names each condition of a filter that Qdrant would
  answer by reading every point, and the index that would answer it. `kdrant check-filter` does it from a
  shell and exits 1 when there is one.
- **Recall, measured** (M82). `measureRecall` runs queries through the index and again with an exact scan,
  and reports the average, the worst query and what the measurement cost. `kdrant recall --min` is the same
  as a gate.
- **A collection held against its declaration** (M84). `planCollection` in `kdrant-migrate` compares a
  collection with a file and `applyPlan` changes what Qdrant can change in place, then reads the collection
  back, because an older Qdrant answers `ok` to a setting it ignores. A change that needs the points copied
  is refused with the reason, and nothing undeclared is removed. `kdrant plan` and `kdrant apply` as well.
- **`kdrant-inmemory`, a client with nothing running** (M81). It passes 68 of the 81 cases both engines are
  held to and refuses the other 13 by name. Random filters and searches are asked of it and of a real
  Qdrant, and have to agree. Multiplatform.
- **`kdrant-ksp`, payload keys from the class** (M80). `@TypedPayload` generates the keys, index
  declarations and typed filter entries of a payload class. Renaming a property stops the filters that used
  it from compiling, and so does a condition its type cannot meet. The string keys stay.
- **Words for an agent** (M94). `kdrant-mcp` has `search_text`, and `describe_collection` says which fields
  it can rank. A model holds words and not embeddings, so this is the search it can do on its own.
  `kdrant search` is the same from a shell.
- **Java** (M78). `KdrantJava.connect` opens a client. Java could not do that before, because the compiled
  name of `Kdrant(...)` is not a Java identifier. `example-java` runs in CI, and
  [STABILITY.md](STABILITY.md#java-interoperability) lists what does not carry over.
- **An SBOM for every module and binary** (M75). CycloneDX, attached to each release.
- **Android, from API 24** (M74). The JVM artifact is the Android one, and needs no R8 rules of yours. A
  sample application shrunk in full mode runs on an emulator on every push, over HTTP and TLS. The
  [README](README.md#platforms) says what an application has to set.
- **An object becomes a payload** with `payloadFrom(article)`, the other half of `payloadAs`. Fields that hold
  their default value are written too, so that a filter finds them.

### Changed

- **The size of the default engine is measured** (M75). It is 10.8 MB in 26 jars. **The README said 3 to 5
  MB, and that was never true**: `2.3.0` resolves to 9.1 MB. OkHttp adds 1.4 MB and Ktor's content negotiation
  is gone, which had come to bring a YAML parser with it. The comparison table is written by a task now, and
  the build fails when either column moves by more than 5%.
- **The REST engine on the JVM is Ktor's OkHttp** and no longer its CIO, for the connections described under
  Fixed. [STABILITY.md](STABILITY.md#upgrading-from-23) says who has something to change. A GraalVM native
  image of the client goes from 45 MB to 57 with it, and the first search of a cold process from 8 ms to 12,
  one run of each. The 37 ms in the README of `2.3.0` also counted creating a collection and writing to it. CI
  fails above 65 MB or 150 ms now, where it used to print both and pass.
- **A write that ends in `wait_timeout` throws `KdrantException.Timeout`.** Qdrant answers 200 to it. A
  caller who had asked to wait was told the write had been applied, and it had not.
- **A missing point is no longer reported as a missing collection.** Qdrant answers 404 to both, and
  `CollectionNotFound` sends a caller to create a collection that is there. It is `InvalidRequest` now,
  with Qdrant's own message. A missing snapshot is treated the same way.

### Security

- **A pinned key no longer vouches for a chain it did not sign.** `TrustAnchors.Pinned` accepted a server as
  soon as any certificate it sent matched a pin, and certificates are public: whoever stood between the
  client and the server could send their own with a copy of the real one behind it. A pin on the server's own
  certificate is still enough by itself. A pin on an authority now holds only for what that authority signed.
- **The gRPC engine honours `trustAnchors`.** It ignored them and used the platform's store, so a client
  configured with a pin connected to any server with a publicly trusted certificate.
- **A credential that cannot be sent is refused without being quoted.** An `apiKey` or `bearerToken` with a line
  break in it, which is what reading one from a file leaves, failed on the first request with an exception that
  contained the whole credential. `KdrantConfig` refuses it now, and says where the character is.

### Fixed

- **The REST engine keeps its connections on the JVM.** It opened a new one for every request, which is what
  Ktor's CIO engine does, so each request paid for a TCP and a TLS handshake and `keepAliveTime` did nothing.
  A search over HTTPS with a server 20 ms away took 98 ms and takes 26. On the same machine it took 3.0 ms and
  takes 0.5, and over plain HTTP 0.6 and 0.4.
- **A vector given as a list is written as fast as an array.** Every number of it became a JSON object
  first, so writing 500 vectors of 384 dimensions took 36 ms and takes 11. Sparse, named and multi-vectors
  go the same way, and what is sent has not changed.
- **`searchAs` brings back the payload it decodes.** It never asked the server for one, so every hit came
  back with `payload = null` unless the call also set `withPayload`. The example in the README did not. An
  explicit `withPayload` still wins.
- **A collection created by a newer server can be read** (M85). A datatype, distance, memory tier, modifier
  or comparator this client does not know made the whole response fail to decode. It reads as `UNKNOWN`
  now, and sending `UNKNOWN` back is refused by name.
- **The gRPC engine reported an unknown distance as cosine**, dropped the memory tier of scalar and binary
  quantization, ignored `wait` on a snapshot, and left `version` out of a scored point.
- **A large upsert over gRPC that failed halfway says how far it got.** It is split into requests like the
  REST one, and only the failure came back. It throws `PartiallyApplied` as REST does.
- **A delete whose filter is empty one level down is refused.** `must { filter { } }` has a condition and
  matches every point.
- **A collection, index or snapshot called `.` or `..` is refused.** A proxy that tidies up paths turns the
  deletion of the index `..` into the deletion of its collection.
- **`kdrant-bom` lists `kdrant-migrate-jvm`**, which a Maven build needs by that name.
- **`describe_collection` in `kdrant-mcp` returns the vectors** its description promised, and `kdrant scroll`
  prints an id as an id rather than as the Kotlin class around it.
- **A slow Maven Central CDN no longer costs a release its GitHub Release.** The resolution check added in
  `2.3.0` ran second-to-last, so when Central had published every artifact and its CDN had not finished
  serving three of the eleven, the check failed correctly and took the four steps after it down with it:
  `2.3.0` was published and resolvable and had no Release object, no attached binaries and no artifact
  metadata, all of which had to be created by hand. A check reports; it does not decide whether to write
  down what already happened. It runs last now, and it polls the modules together rather than one after
  another, so the budget is one wait for the slowest rather than the sum of eleven.

### Internal

- **What Qdrant has and Kdrant does not is a list the build checks** (M88). Every operation and request
  field of the vendored OpenAPI document and proto definitions is either sent by a scenario or listed as
  left out with a reason. A listed entry that no longer exists upstream fails too.
- **The pin is Qdrant 1.21.0, and the dependencies moved with it** (M86): Kotlin 2.4.20 to 2.4.21, Ktor
  3.5.2 to 3.6.3, gRPC 1.84.0 to 1.86.0, protobuf 4.36.1 to 4.37.1, Spring Boot 4.1.1 to 4.2.1, Spring AI
  2.0.1 to 2.1.1, langchain4j 1.20.0 to 1.25.0, Koog 1.2.0 to 1.5.0, Micrometer 1.17.1 to 1.18.1, Gradle
  9.7.1 to 9.9.4 and ktlint-gradle 14 to 15 among them. The grouped update had been red for one deprecated
  Ktor call.
- **Kotlin stays at 2.4.** Kotlin 2.5 refuses to compile `macosX64` and `iosX64`, and a minor may not drop a
  target it publishes. Dependabot no longer proposes it, so it cannot hold the other updates back.
- **The integration suites run from a Qdrant binary** where there is no Docker (M87), through
  `KDRANT_QDRANT_HOME`. The variables that choose a server are test inputs, because a run that skipped
  everything was cached as a pass.
- **The [API reference](https://nacode-studios.github.io/Kdrant/) has versions** (M79). It described `main`,
  so it listed functions no release had. It carries every minor since 0.2 now, each built from its tag, with
  a selector, and a release adds its own. It covers all eleven modules with something to call, where it had
  five, and each declaration links to its source.
- **A benchmark run is compared with a committed baseline** (M77). The workflow runs the harness on ten machines,
  holds every figure against the official client on the same machine, and reports what left a band measured
  from the run itself. [`benchmarks/README.md`](benchmarks/README.md#has-something-become-slower) says how a new
  baseline is accepted. Its tables come from that run. One of them had said, from a single machine, that a
  tenant index makes a search 10% faster at 20 000 points, and on ten there is no difference.
- **One issue about new Qdrant versions** (M76). The weekly check opened one per release, and five were open
  at once. It keeps a single one, with what the client contract makes of the new version and what its
  release notes ask of a client.
- **CI asks again for a plugin that did not download.** Three of 59 jobs ended before they built anything,
  because a repository did not answer. Each job makes up to three attempts now, and the build and its tests
  still run once.
- **The release opens the Windows build of Qdrant with what Windows has.** It called `unzip`, which GitHub's
  Windows machines no longer carry.
- **The version matrix had stopped measuring anything.** Gradle restored the test task FROM-CACHE on every
  run after the one that first produced the table, so the matrix never executed, wrote no report, uploaded
  no artifact, and the job reported success throughout. The README's table named Qdrant `v1.19.0` and 39
  contract cases while the pin was `v1.19.1` and the contract had 46. It runs with `--rerun` now, because
  the job's product is a measurement rather than a verdict and Gradle cannot tell the difference, and a
  missing table is an upload error: a cell that fails against an older server is what this publishes and
  must not fail it, but a run that measured nothing is a defect. The workflow also takes a manual dispatch,
  so re-measuring does not need a commit.
  The first real run corrected a claim in `2.3.0`, which is the point of having it: relevance
  feedback is not part of the 1.19 surface. Qdrant has served it since 1.17.0, the matrix showed it passing
  there, and that section said otherwise.

## [2.3.0] - 2026-09-10

Tiers 10 and 11, complete, in one version. The theme is tracking the server this client exists to speak to,
and measuring what had only been asserted.

Qdrant 1.19's query and storage surface is reachable: prefix matching, slice filtering, memory tiers and
4-bit storage. Relevance feedback joins them and is not one of them: Qdrant has served it since 1.17.0 and
nothing here could ask for it. Which Qdrant this client is pinned to is one fact with a check behind it
rather than fourteen copies, and a scheduled job notices when upstream moves. Reads can be pinned to a
replica and the cluster quota can be read rather than discovered. The CLI grew the half that was cut and a
Windows binary, and both it and the new MCP server run against a real Qdrant on every push rather than for
the first time at a tag. And the comparison benchmark has numbers, including the four rows where Kdrant
loses.

**Post-`1.0`, a version follows API impact and nothing else**, which is why two planned minors are one. Both
tiers are additive, and two tags on the same tree would make "when did that land" a question with two
answers. Tier 11's release item records the same decision Tier 9's did at `2.2.0`.

**What it does to a jar swap.** Every call site from `2.2.0` compiles unchanged, and
`git diff v2.2.0 v2.3.0 -- '*/api/*.api'` removes 132 lines, so this is a recompile rather than a drop-in.
Nineteen public data classes gained a defaulted property and their constructors and generated `copy`
changed shape with it, which is the case [STABILITY.md](STABILITY.md) already names. The one that is not a
data class is `count` and `retrieve` on `QdrantClient` and `QdrantTransport`, which gained `routeAffinity`
on the end. Nothing was renamed and nothing was removed, and `payload` on `CreateCollectionRequest` was
appended rather than placed beside the flag it overrides, deliberately, so no `componentN` shifted meaning.

### Added

- **Prefix matching, and the keyword index that serves it** (M56). `matchPrefix(key, prefix)` joins the
  filter DSL, and `keyword { prefixMatching = true }` builds the index that answers it without scanning.
  The index is an accelerator rather than a precondition, unlike the one `matchPhrase` needs: without it
  the condition is still correct and is checked point by point, and only strict mode with unindexed
  filtering off refuses it outright. The two transports spell the option differently, which is the trap
  this shipped with: REST takes a boolean and gRPC an empty message whose presence enables it. The model
  carries the boolean and each engine renders it, asserted on both sides.
- **Relevance feedback, the eleventh query variant** (M57). Qdrant 1.17.0 and later.
  `relevanceFeedback { }` takes the vector or
  point the original query used, the results a downstream evaluator graded and the score it gave each
  one, and Qdrant's linear strategy with its coefficients. `recommend` was the closest thing available
  and it is not the same: it treats examples as a target, where this takes a graded response to a query
  that already happened. The points named in the feedback do not come back, which suits the loop it
  belongs to and is not what "rerank" suggests, so both the KDoc and the contract say so.
- **Slice filtering** (M58). `slice(index, total)` selects one of `total` deterministic partitions of
  the id space, so a scroll can be split across workers without guessing how the ids are distributed
  and a sample can be reproduced. Qdrant hashes the id with SipHash-2-4, so the split is uniform for
  UUIDs from an upstream system, and slices of different totals nest: slice 0 of 4 is inside slice 0 of 2.
- **Memory tiers and 4-bit primary storage** (M59). Every component that took an `onDisk` or `alwaysRam`
  flag now also takes `memory`, which is `cold`, `cached` or `pinned`, and a collection places its
  payload with `payloadMemory`. `VectorDatatype.TURBO4` stores only 4-bit quantized vectors and keeps no
  originals. Where a caller sets both a tier and a flag the tier wins, which is Qdrant's rule and is
  stated in [STABILITY.md](STABILITY.md) and on every `memory` property.
- **Per-query IDF corpus.** `params { idfCorpus { ... } }` computes sparse-vector IDF statistics over
  the points matching a filter rather than over the whole collection, which is what a per-tenant BM25
  score needs. This arrived in Qdrant 1.19 with the four milestones above and had no board item, which
  is the gap the release watch below exists to close.
- **`min`, `max` and `acosh` in formula expressions.** Three variants Qdrant 1.19 added to its
  expression language, absent here for the same reason.
- **`kdrant-mcp`, an MCP server for Qdrant that is a binary** (M72). The only MCP server for Qdrant is
  written in Python, so every agent that searches a collection reaches it through an interpreter and a
  dependency tree. For a process an agent spawns and kills repeatedly that is most of what distinguishes
  one server from another, which is why this one is native: 7.9 MB on macOS, 9.1 MB on Windows, and
  published for Linux x64 and arm64 beside the CLI by the same release job. Six read tools are on by
  default and `upsert_points` and `delete_points` are off unless the operator passes `--allow-writes`,
  because letting a model write to an index is a different risk class from letting it read one. Nothing
  reaches stdout but JSON-RPC, which took work: the MCP SDK logs through a library whose default prints a
  banner there before the handshake, and a client would have seen a parse error and disconnected.
- **Deterministic read routing** (M61). `routeAffinity` on the search, scroll, count and retrieve paths
  sends Qdrant's `X-Qdrant-Route-Affinity` hint, so reads carrying the same token are served by the same
  replica. It is the light answer to read-your-own-writes on a replicated collection: the lever available
  before it was `wait = true` on the write, which blocks the writer to fix a reader. Per request rather
  than per client, because the thing that should be sticky is one reader's session. The token travels as
  a header over REST and as gRPC metadata under the same key, so a batch, which is one call either way,
  is refused rather than half-honoured when its searches ask for different replicas.
- **The second half of the command line** (M65). `kdrant health` reports the three probes separately and
  exits on readiness, because a node that is alive and not ready is the state an operator is usually
  looking at and a single verdict would hide it. `kdrant collection create|describe|delete` covers the
  lifecycle `kdrant collections` only listed. `--shard N` scopes any snapshot action to one shard, which
  is how a sharded collection is actually snapshotted and restored, and `kdrant storage-snapshot` covers
  the whole node. It is still not a query tool.
- **A Windows binary** (M65). `mingwX64` compiled and shipped nowhere for two releases. It is now built,
  proven against a real Qdrant on a Windows runner, checksummed and attested like the other two, and
  attached to the release as `kdrant-windows-x64.exe`.
- **The cluster-wide quota, read rather than discovered** (M62). `quotas()` returns the limits in force
  and the utilization each peer reports against them; `updateQuotas(config)` replaces them. A quota a
  caller can only learn about by being refused is a caller that retries into the same wall:
  `RateLimited` says waiting is worth it and cannot say how much room is left. The update replaces rather
  than merges, which is stated where a caller would look, because a config naming one limit silently
  drops the others. REST only, and the gRPC engine refuses both by name.

- **The parts of a collection that could be created and never changed** (#149). `updateCollection` now
  carries `params`, so a collection's replication factor, write consistency, read fan-out and payload
  placement can be changed after it exists. That last one is why it mattered: memory tiers arrived in 1.19
  and `payloadMemory` set placement at creation, so moving a collection from `cold` to `cached`, which is
  the whole point of a tier, meant recreating it. A field left out of the diff stays as it was, and the
  contract asserts that rather than assuming it.
- **The quantization families this client could not ask for** (#150). `QuantizationConfig.Product` takes a
  compression ratio and `QuantizationConfig.Turbo` takes one of TurboQuant's four bit sizes, beside the
  scalar and binary that were already there. And the read side, which is the half that decides recall:
  `params { rescore(oversampling = 2.0) }` preselects from the quantized index and ranks that larger set
  against the originals. A collection quantized to a quarter of its size answers from the approximation
  unless something asks otherwise, so a caller who never set this had traded accuracy they did not choose
  to trade.
- **`enableHnsw` on every payload index, and a stemmer on the text index** (#151). `enableHnsw` controls
  whether Qdrant builds the extra HNSW links for a field, which is what makes a filtered search read the
  matching points instead of walking the collection: it needs `payloadM` above zero to do anything, so a
  caller could previously ask for half of a multi-tenant layout. The text index takes a Snowball stemmer
  for nineteen languages, `StemmingAlgorithm.Disabled` for the explicit off that 1.19 added, and
  `asciiFolding`. Stemming is asserted by behaviour against a real server, because `getCollection` reports
  an index's data type and not the parameters it was built with.

### Changed

- **The Qdrant this client is pinned to is now one fact rather than fourteen** (M60). `qdrantVersion` in
  `gradle.properties` is the pin, and `verifyQdrantPin` fails the build when anything else in the
  repository names a newer Qdrant. The version had drifted where it mattered least visibly: the vendored
  OpenAPI document said v1.18.2 in its README and was a `master` snapshot taken before 1.19.0 shipped,
  so the contract test validated request bodies against fields no released server had. The document
  cannot say where it came from, because Qdrant ships `"version": "master"` under `info` at every
  released tag, so `verifyVendoredQdrant` fetches the pinned tag and compares byte for byte instead, over
  the protobuf definitions as well as the schema. `refreshVendoredQdrant` moves them together, and both
  vendored copies now come from v1.19.1.
- **The degraded-state classifiers are one implementation rather than two** (#154). Each engine carried
  its own copy of the matchers that read a downed shard or a read-only node out of an error message, and
  the copies diverged: one learned `timed out` and not `timeout`. They live in `kdrant-core` now, beside
  the exception types whose `retryable` flag they decide, and the table of phrasings is asserted once.
  Adding a phrasing changes both engines without either being edited.
- **The contract test covers every operation its own name claims** (#152). `searchMatrixPairs`,
  `searchMatrixOffsets` and `updateCollection` send request bodies and were not in it, which only became
  visible when the guard started naming its operations instead of counting them. Forty bodies now validate
  against Qdrant's published schema.
- **The contract test names the operations it covers rather than counting them.** A count is a check
  somebody eventually lowers to make a build pass. Naming them means dropping one has to be written down.
- **A release publishes itself, and says whether it resolved** (M67). Every module sets
  `automaticRelease = true`, so a deployment releases once the Portal has validated it instead of
  waiting for somebody to press Publish. Twice nobody did: `2.0.0` and `2.2.0` were both tagged,
  attested, green everywhere, and unresolvable. The manual step was meant to be the last look before an
  artifact became permanent, and in practice it was a button pressed because the workflow was green.
  What actually stood in for it is the new step beside it, which asks Maven Central for every artifact
  the release claims and fails when one does not answer.
- **The CLI runs on every push, not only at a tag** (M66). `2.2.0` took three release attempts and all
  three failed in the CLI job, on defects any push could have caught, because nothing below the release
  workflow had ever started the binary. The proof script moved into `.github/scripts/prove-cli.sh` and a
  CI job runs it against a real Qdrant on every push, so the release is now the second time the tool
  runs rather than the first.
- **The shared client contract covers the new surface against a real server.** Prefix matching before and
  after the index that serves it, relevance feedback reranking a query it was given, four sliced scrolls
  reading a collection exactly once between them and repeatably, and 4-bit storage with a memory tier per
  component round-tripping through `getCollection`. All four run over both engines. Three of them need
  Qdrant 1.19; relevance feedback needs 1.17, and the version matrix is what says which is which.

- **The RAG example uses what the library became** (M71). It was written for the `1.x` line and had
  stayed there: `upsert` in a loop, a dense-only search, no index parameters, and a catch that treated
  every failure the same. It now ingests through `ingest` with the resume token on disk, retrieves over
  a dense and a sparse ranking fused by reciprocal rank with the sparse vector weighted by the server's
  own IDF, creates its payload indexes with the parameters its filters need, and answers `503` or `502`
  from `retryable`. Its README says which release each of those arrived in, so the next reader can tell
  what is current. It did not grow a second purpose: there is still nothing to configure.
- **Every `TrustAnchors` row says why it is empty** (M63). Windows offers no per-handle root override
  and never will, so a private CA goes in the machine store and that is the answer rather than a gap.
  Linux cannot pin because Ktor's Curl engine exposes `caInfo`, `caPath` and `sslVerify` and nothing
  else, so libcurl's pinning option is unreachable without an upstream change. Darwin could take a
  bundle through the challenge handler Ktor does expose, and will not until there is a test proving it
  rejects a chain the bundle does not anchor, because custom trust evaluation is the code that is wrong
  in a way nobody notices. No row is left reading as work in progress.
- **The comparison benchmark has numbers** (M68). The harness shipped in `2.2.0` and had never been run,
  which mattered because the missing half is the one that contradicts the assumption that ergonomics were
  bought with throughput. It has been run, and it says Kdrant loses every row: 2.5x slower than the
  official client on a single search and 9.3x on a 500-point upsert. It also gained a third column,
  Kdrant over its own gRPC engine, because without one every gap is a gap against protobuf before it is a
  gap against a library. Over the same protocol the gap is 8% to 30%, and the worst row is partly a
  round trip rather than serialization: Kdrant splits an upsert at 256 points by default and sent two
  requests where the official client sent one.
- **Multi-tenancy is measured** (M64). A tenant-indexed collection and a plainly-indexed one, same points
  and same filtered search: the tenant index is about 10% faster on the mean and 20% at the 99th
  percentile, over 20 000 points across 50 tenants. That is close to the floor of what the layout can be
  worth, because a collection that small has almost nothing to colocate, and it is published anyway so a
  reader knows what the small end looks like rather than assuming either way.
- **The JMH harness is compiled by CI.** It had not compiled since the official client moved `PointId`
  between generated classes at 1.19, and nothing noticed because the benchmark source set is not part of
  `build`.
- **The README says Kdrant is a client** (M70). An ARM target, a 37 ms cold start in 42 MB and a 5.7 MB
  static binary read together as a project that could hold an index on a device. It cannot: it talks to
  a Qdrant over a network, and the answer for a device that has to answer offline is Qdrant Edge. The
  Platforms section now draws that line rather than leaving a reader to work it out.

### Deprecated

- **`StrictModeConfig.maxDiskUsagePercent` and `maxResidentMemoryPercent`.** Qdrant 1.19 replaced the
  per-collection ceilings with the cluster-wide quota API: it removed the disk one from the REST schema
  and reserved its gRPC field, so a 1.19 server accepts the setting and never enforces it, and it
  deprecated the memory one, which it still enforces and plans to remove in 1.21. Two minors from
  introduction to deprecation is short enough to look like churn, so: they were added in `2.2.0` because
  a node refusing writes while still serving reads is the degraded state a client most needs to be
  predictable in, and that argument still holds. What changed is where the limit is set. Both stay until
  `3.0` on the same policy as everything else.

### Fixed

- **A downed shard is reported as retryable whichever way Qdrant words it.** A node whose only replica for
  a shard is gone answers `1 of 1 read operations failed: Timeout error: Deadline Exceeded ... "Healthcheck
  timeout 2000ms exceeded"`, depending on which check gives up first. The matcher that reads a degraded
  cluster out of a message knew `timed out` and not `timeout`, so that one fell through to a plain server
  error and told the caller not to retry a condition that clears in seconds. Both engines carry their own
  copy of that matcher, which is how they came to disagree; both are fixed, and the duplication is filed.
  Caught by the `:latest` cell of the integration matrix, which is what it is for.
- **An ingest whose source dies now hands out the checkpoint it earned.** The batches still in flight
  when the source threw were cancelled where they stood, so whether a run reported any checkpoint at
  all depended on which request happened to come back first, and a run killed early enough could report
  none — leaving nothing to resume from in exactly the case the token exists for. The source's failure
  is now held until those batches have drained and reported, then thrown, which is what a batch failure
  already did and for the same reason: a batch cancelled after the server accepted it is a point the
  collection holds and no token counts.

### Internal

- **Fifteen dependency versions moved, across three Dependabot groups.** Kotlin 2.4.10 to 2.4.20, Gradle
  9.6.1 to 9.7.1, JUnit 6.1.2 to 6.1.3, Kotest 6.2.3 to 6.2.4, Spring Boot 4.1.0 to 4.1.1, Spring AI 2.0.0
  to 2.0.1, langchain4j 1.18.1 to 1.20.0, Micrometer 1.17.0 to 1.17.1, Koog 1.1.1 to 1.2.0, gRPC 1.83.1 to
  1.84.0, protobuf 4.35.1 to 4.36.1, OpenTelemetry 1.64.0 to 1.65.0, Guava 33.6.0 to 33.7.1, the binary
  compatibility validator 0.18.1 to 0.18.2, and the GraalVM build tools 1.1.6 to 1.1.12. No source change
  was needed for any of them.
  One had a consequence worth naming. `io.qdrant:client` went to 1.19.0, and Qdrant moved `PointId` out of
  its `Points` class when it split its protos, so the comparison benchmark stopped compiling. Nothing
  reported it, because the JMH source set was not part of `build`. It is now.
  Kotlin 2.4.20 adds one line to the public API dump on its own: `KdrantException.RateLimited` gains an
  explicit no-argument constructor where 2.4.10 emitted only the synthetic bridge. Additive to the ABI,
  with no source change behind it.
- **Two Dependabot branches were applied by hand rather than merged**, because each predated a merge that
  had touched `gradle/libs.versions.toml`. Taking the file wholesale reverts the catalog, and the second
  time it did: the build failed on three entries the MCP module needs. A bump that reverts a catalog is not
  a bump.

## [2.2.0] - 2026-08-06

Tiers 8 and 9, complete. The theme is the distance between a request this client can build and one that
has been shown to work, and the client's behaviour where a cluster is not healthy. `matchPhrase` now
matches something. Sparse and hybrid search meet a server. Metrics report from both engines. The public
API is tracked per native target rather than only for the JVM, and the compatibility promise says what
it means for a klib. A degraded cluster reports itself. And there is a binary.

### Added

- **The payload index parameters Qdrant takes** (M43). `createPayloadIndex(name, field, schema)` sent a
  field name and a type, which was the entire request the client could build. A builder overload sends
  the rest: a text index chooses its tokenizer, token lengths, lowercasing and phrase matching; an
  integer index chooses whether it answers lookups, ranges or both; keyword and uuid indexes take
  `isTenant`, integer, float and datetime take `isPrincipal`, and all of them take `onDisk`. The
  four-argument call is unchanged and still there.
  Two of those decide whether a query works rather than how fast it is. `matchPhrase` was in the filter
  DSL and deliberately absent from the contract, because Qdrant matches a phrase only against an index
  built with `phrase_matching: true` and nothing could ask for one, so the filter was accepted and
  matched nothing. The contract now asserts it, over both engines, and the comment explaining why it
  could not is deleted rather than reworded.
- **Sparse, multi-vector and hybrid search in the shared contract** (M44). `sparseVector`,
  `querySparse`, `queryMulti` and reciprocal-rank fusion were public API for four releases with nothing
  but body assertions behind them, which is the gap between a request that is well formed and one that
  works. The contract creates a collection carrying a dense and a sparse vector, upserts points with
  both, runs an RRF hybrid query and a DBSF one, exercises IDF scoring where the server rescales what
  was sent, stores and queries a multi-vector collection, and asserts that a query naming a vector the
  collection lacks is refused. All of it over both engines against a real Qdrant.
- **Server-side inference** (M48). Qdrant takes `Document`, `Image` and `InferenceObject` wherever it
  takes a vector, and Kdrant could not express the request. `VectorData.Inference` and
  `QueryInterface.Inference` carry one, with `document(...)` on the point builder and `queryDocument(...)`
  on the search builder for the common case. Kdrant still embeds nothing: it bundles no model and takes
  no dependency on an inference library, and this carries a request naming what to embed and with which
  model exactly as a filter carries what to match. The round trip needs a provider configured on the
  server, so it runs where one exists and is skipped where it is not, while both request shapes are
  validated against Qdrant's own OpenAPI document on every build.
- **An ingest that owns batching, concurrency and resume** (M55). `QdrantClient.ingest` takes a `Flow`
  and owns the parts that were the caller's: batching by count and by serialized size, a bound on
  requests in flight, retry of a batch rather than of the stream, and an `IngestCheckpoint` naming the
  points the server acknowledged. The count advances only over an unbroken prefix, so a batch
  acknowledged while an earlier one is still being retried never moves it and a resumed run cannot skip
  a point that was never written.
  The token is a lower bound rather than an equality, and the difference is the whole safety argument. A
  batch that was in flight when a run died may already have been applied, and an acknowledgement that
  never came back cannot move a checkpoint, so the collection can hold more than the token claims.
  Resuming therefore re-sends a few points that are already there, which upsert makes free; a token that
  could over-claim would skip points and lose them without a trace. `batchUpdate` and `upsert` are
  unchanged and still there.
- **TLS a native consumer can configure** (M47). `useTls` decided whether to speak HTTPS and nothing
  decided which certificate to accept, and the documented escape hatch, `configureClient`, hands back a
  star-projected Ktor config that cannot open an engine-specific block. `KdrantConfig.trustAnchors`
  takes `TrustAnchors.System`, a `Pem` bundle, or a set of pinned public keys. The JVM honours all
  three, Linux honours a PEM bundle through libcurl, and iOS, macOS and Windows honour the system store
  their platform owns. A configuration a target cannot honour is refused when the client is built,
  naming the platform and the store to put the certificate in, rather than falling back to system trust
  and looking like it complied. The KDoc names the store each engine reads.
- **`KdrantException.retryable`, and three failures a degraded cluster used to hide** (M52).
  `ReadOnly` is a node refusing writes while still serving reads, which is not the same event as a
  credential being refused; `ShardUnavailable` is a shard with no live replica, where the collection
  exists and part of it is unreachable; `PartiallyApplied` reports how many points a split upsert wrote
  before it failed, so the choice between re-sending everything and losing the rest is made with a
  number. Every exception in the hierarchy now says whether the same request could succeed later.
  `kdrant-testkit` grew `QdrantCluster`, a real two-node cluster in Docker, and
  `DegradedClusterContract`, which stops a node and lowers a strict-mode ceiling and asserts what the
  client does. Both engines run it.
- **`StrictModeConfig`** on `createCollection` and `updateCollection`: the per-collection limits Qdrant
  enforces on the requests it accepts, including the disk and memory ceilings past which a node refuses
  writes and keeps serving reads. Added as part of M52, because it is what makes that state reachable
  from a test rather than from an incident.
  Its KDoc names which server versions enforce which limit, which is not decoration. Qdrant 1.18 refuses
  writes over the disk ceiling and Qdrant 1.19 does not, having deprecated that family in favour of a
  global quota API. The degraded-cluster contract found that by passing against the pinned version and
  failing against `latest`, which is the version matrix earning its place on its first run.
- **`kdrant-cli`** (M49). One static binary per platform for the operations that are not requests:
  `migrate`, `snapshot create|list|download|restore|delete`, `collections` and `scroll`. No JVM, no
  classpath, no install step. It is not published to Maven Central; the binaries are built on two
  runners, run against a real Qdrant before they are allowed near a release, attested with SLSA
  provenance and attached to the GitHub Release with their checksums. It cannot embed, so it migrates
  what does not need re-embedding, and the help text says so.
  `kdrant migrate` creates the target from the source's own vectors rather than asking for a size and a
  distance the person at the terminal did not choose, and `--shards` and `--replicas` override, which is
  what makes `kdrant migrate a b --shards 4` a re-shard. The first release build found that it did not:
  the migration refused because the target did not exist, which is true of every collection nobody has
  made yet and therefore of the whole command.
- **The client contract against four Qdrant versions** (M50). `QdrantVersionMatrixIntegrationTest` runs
  the shared contract against the four most recent minors and writes the result into the README between
  generated markers. It does not fail the build: a cell that is red against an older server is the
  information the matrix exists to publish, and a matrix that fails a release for being honest is a
  matrix that gets deleted. The blocking check is unchanged, against the pinned version and `latest`.
- **A benchmark against `io.qdrant:client`** (M51). Every number this repository published compared
  Kdrant to Kdrant. `OfficialClientComparisonBenchmark` runs both clients against the same server, the
  same data and the same JVM over a single search, a batch search, an upsert of a large batch and a full
  scroll. The official client is a benchmark dependency and reaches no published POM.

### Changed

- **Metrics moved to the transport seam** (M45). `kdrant-micrometer` was a Ktor client plugin, so a
  client built with `KdrantGrpc` published no metrics at all and nothing said so. It is now a
  `QdrantTransport` decorator, the same seam `kdrant-otel` traces, installed the same way:
  `decorateTransport = kdrantMetrics(registry)`.
  The tags change with it, and the cost belongs here rather than in a release note nobody reads. The
  `operation` tag stops being a route template such as `/collections/{collection}/points/query` and
  becomes the operation, `query`, which is the vocabulary `db.operation.name` already uses on the span.
  `method` and `status` are gone, because neither exists on a gRPC call and a tag present on one engine
  is a tag no dashboard can rely on. `outcome` gains `CANCELLED` and reports the exception subclass
  instead of an HTTP class. Dashboards built on the old values need editing. Installing through
  `configureClient` still works and is deprecated, with the replacement in the message.
- **A TLS failure is a `KdrantException`.** A refused certificate is not an `IOException` on every
  platform, so `CertPathValidatorException` and `CertificateException` used to escape the transport seam
  and reach a caller who had been told every failure there is a `KdrantException`. They are wrapped in
  `KdrantException.Transport` now, with the cause kept.
- **`STABILITY.md` states the `2.x` promise per artifact type** (M53), including what a minor may and
  may not do to a klib, why narrowing a declaration to fewer targets is a removal, what a Kotlin
  compiler upgrade is allowed to do, and what happens when a Qdrant change forces a signature change.
- **The Kotlin/JS exclusion is argued in the README** (M54) rather than in a comment in a build file. A
  browser cannot reach a Qdrant without CORS on the server, a Qdrant reachable from a browser is
  reachable from anyone, and an API key shipped to a browser is a published key. The README names what
  would change the answer; the build-file comment is deleted rather than duplicated.

### Deprecated

- `KdrantMetrics`, the Ktor client plugin, and `HttpClientConfig<*>.kdrantMetrics(...)` that installs
  it. Both keep working for one minor. Use `decorateTransport = kdrantMetrics(registry)`, which covers
  both engines.

### Internal

- `STABILITY.md` gains an [Upgrading from `2.1`](STABILITY.md#upgrading-from-21) section naming the
  twelve lines this release removes from the API dumps, all of which are a defaulted parameter changing
  the signature Kotlin emits or a class becoming open, and none of which is a capability going away. The
  count came from `git diff v2.1.0 v2.2.0 -- '*/api/*.api'` rather than from an impression.
- **The public API is tracked per native target** (M46). `apiDump` writes a `.klib.api` beside the JVM
  dump for every multiplatform module, merged and target-annotated, so a declaration present on some
  targets and not others is a diff rather than silence. The dump can only be regenerated on a host that
  builds the Apple targets: `CONTRIBUTING.md` says so, and the macOS job in CI runs `apiCheck` for
  exactly that reason.
- `kdrant-micrometer` gained a Testcontainers integration test that runs the same operation over both
  engines and compares the meter ids, which is the claim the module now rests on.
- The release workflow builds the CLI binaries on two runners, proves each against a real Qdrant, and
  attaches them to the GitHub Release with SLSA provenance and checksums.
- The benchmarks workflow exposes Qdrant's gRPC port, because the official client speaks it.
- Dependency and action bumps that landed between the tier work and the tag: Ktor 3.5.1 to 3.5.2,
  langchain4j 1.18.0 to 1.18.1, Guava 33.5.0 to 33.6.0, and `io.qdrant:client` 1.15.0 to 1.18.3, which
  is a benchmark dependency and reaches no published POM. Two GitHub Actions moved by a major:
  `actions/attest-build-provenance` v3 to v4 and `actions/download-artifact` v7 to v8, both in
  `release.yml`. A grouped minor or patch bump with green CI needs no entry; a major does, and a
  workflow that ships no API still decides how this project releases.


## [2.1.0] - 2026-08-02

Tier 7, complete. Four claims that were previously compiled, argued or asserted are now things a build
proves: the REST engine runs on every target `kdrant-core` does and the shared contract runs from a
native binary, a scoped token is a credential the client knows about, a native image is built and made
to search, and every published POM names the platforms that module actually has.

### Added

- **`kdrant-transport-rest` is multiplatform** (M38). `kdrant-core` had compiled for eight
  Kotlin/Native targets since `2.0.0`, and not one of them could send a request: the engine lived in
  `src/main` and was Ktor CIO on the JVM, so an iOS build got the models, the query DSL and the filter
  builders with nothing to put them on the wire. `RestQdrantTransport` is in `commonMain` now and the
  engine is chosen per target — CIO on the JVM, unchanged; Darwin on iOS and macOS; Curl on Linux;
  WinHttp on Windows. An iOS or Linux consumer depends on the same `kdrant-transport-rest` coordinate a
  JVM one does.
  Two engine choices have consequences worth knowing before a stack trace tells you: Darwin is
  NSURLSession and inherits App Transport Security, so a plaintext `http://` Qdrant is refused by the
  platform before Kdrant sees the request, and Curl links against the system libcurl, which a slim
  container image may not have. Kotlin/JS stays out for the reason already written in `kdrant-core`.
- **`kdrant-testkit` is multiplatform**, which is what makes the above more than a compilation
  exercise. The behavioural contract both engines are held to moved to `commonMain` as
  `QdrantClientContractSuite`, which knows no test framework; the JUnit and Testcontainers wrapper
  stays on the JVM and still declares one test per behaviour. CI runs the same suite from a `linuxX64`
  and a `macosArm64` binary against a real Qdrant.
- **Scoped access** (M39). `KdrantConfig` takes a `bearerToken` beside `apiKey`, mutually exclusive
  with it: a Qdrant JWT narrowed to read-only, to named collections, or to a payload filter deciding
  which points a caller may see at all. Both engines send it — `Authorization: Bearer` over REST, the
  same header as gRPC metadata — because the credential belongs to the config rather than to the wire.
  `kdrant-testkit` signs one for tests through `QdrantJwt`; minting tokens for a running system stays
  Qdrant's job.
- **`KdrantException.Forbidden`**, a subclass of `Unauthorized`, for HTTP 403 and gRPC
  `PERMISSION_DENIED`. A read-only token refused on a write is a different fact from a missing key, and
  only one of them is worth retrying. Being a subclass keeps an existing
  `catch (e: KdrantException.Unauthorized)` catching it and keeps a `when` over the sealed hierarchy
  exhaustive.
- **`kdrant-otel`** (M41), a new module: one OpenTelemetry client span per operation, on the transport
  seam, so one implementation covers both engines and a third would inherit it. Attributes follow
  OpenTelemetry's database conventions rather than an invented vocabulary. No payload value, vector or
  filter reaches an attribute, and a failed span carries the exception type rather than the server's
  message, because Qdrant quotes the request back in its errors. It depends on the OpenTelemetry API,
  never the SDK, so the exporter stays the consumer's.
- **`kdrant-migrate`** (M42), a new module: `migrateCollection(from, to, alias)` copies a collection
  into one with a different vector size, verifies the result, and moves an alias so readers cross in one
  step. It resumes from a cursor after an interruption rather than starting over, and the alias moves
  only after the counts match and a sample of queries returns the same neighbours from both collections
  above a stated recall. A failed check throws `MigrationVerificationFailed` with the numbers in it and
  leaves the alias where it was: a tool that swaps because the copy finished without throwing is a tool
  that will one day point production at an empty collection.
- `decorateTransport` on `Kdrant(...)` and `KdrantGrpc(...)`, the hook `kdrant-otel` needs and the
  place a caching or rate-limiting decorator of your own goes.
- `ScrollBuilder.startAt`, the id cursor a resumable job over a collection needs. It came out of M42
  and is worth more than the migration.
- A GraalVM native image (M40). `example-native-image` is compiled with `--no-fallback` in CI and made
  to answer a real search against a real Qdrant, so the README's claim is a job that fails the day a
  dependency starts reflecting rather than a sentence in a table. Measured: **37 ms** from process start
  to first search, in a 42 MB static binary. The comparison table quotes that instead of the word
  friendly.
  Building it settled the claim in the second of the two ways it could go. One thing does reflect: Ktor
  resolves a serializer from the response type at run time, and kotlinx-serialization answers by looking
  for the compiler-generated `$$serializer`, which a native image cannot find unless the class is
  registered. `kdrant-transport-rest` now ships that registration in its own jar, generated from the
  classes on the classpath rather than written by hand, so a model added tomorrow is in the file the
  same day and a consumer building a native image writes nothing.

### Changed

- **Every published module's POM description now names the platforms that module actually has**, and
  `verifyPublishedDescription` fails the build when one stops being true. The description Maven Central
  serves for `kdrant-core:2.0.0` ends with "Core module for RAG and embedding search on the JVM",
  which klibs.io was about to put next to badges reading iOS, macOS, Linux and Windows generated from
  the same artifact's own tooling metadata. It did not go stale by accident: everything else moved at
  `2.0.0` and the POM did not, because nothing reads it. The em dashes went with the correction.
- **A credential no longer requires TLS when the host is a loopback address.** A key sent in the clear
  across a network is a key someone else has; a request to `127.0.0.1` never reaches a network. This
  only accepts configurations that were previously rejected, and it is what makes a local Qdrant with
  an API key work without a certificate.
- **Three signatures changed shape, and all three need a recompile rather than a jar swap.**
  `Kdrant(...)` and `KdrantGrpc(...)` gained `decorateTransport`, and `KdrantConfig` gained
  `bearerToken`. Every parameter is optional and every `2.0.0` call site compiles unchanged, but a
  default parameter changes the signature Kotlin emits, so an application compiled against `2.0.0`
  that swaps in the `2.1.0` jar without rebuilding will not find them. This is the case
  [STABILITY.md](STABILITY.md#what-may-still-change-in-a-minor) already describes for data classes,
  now stated for functions and constructors too. `git diff v2.0.0 v2.1.0 -- '*/api/*.api'` shows the
  seven removed lines, and nothing else was removed.
- `KdrantException.Unauthorized` is `open`, so `Forbidden` can extend it. Opening a class removes
  nothing a caller could use.
- `kdrant-transport-rest`'s JVM classes are published as `kdrant-transport-rest-jvm`, the same move
  `kdrant-core` made at `2.0.0`. A Gradle build resolves the variant from the plain coordinate and
  changes nothing; a Maven build naming `kdrant-transport-rest` has to move to the `-jvm` one.

### Fixed

- `ScrollRequest.offset` was documented as the id to start **after**. It is inclusive, which is what
  the paging code has always relied on and what Qdrant returns as `next_page_offset`.
- The count of operations Qdrant serves over HTTP only was eleven in five places and is fourteen.
  It was written into a KDoc once and never counted, and from there it reached the README, this
  changelog, the stability policy and the migration guide. `grep -o 'restOnly("[a-zA-Z]*")' | sort -u |
  wc -l` settles it, and the number now comes from that rather than from memory.
- `STABILITY.md` said `2.0.0` broke nothing but the artifact layout. It broke two things: that, and
  `ScrollRequest`/`SearchRequest` gaining a `shardKey` parameter, which changed their generated `copy`
  and `componentN`. The upgrade section names both.

### Internal

- The release workflow's linked-artifacts step can no longer fail a release. On the `v2.0.0` tag it
  returned 404 for a digest that does have an attestation and took down a job whose jars were already
  published and attested. A metadata step that can undo a successful publish is worth less than the
  metadata, so it is `continue-on-error` with a per-artifact fallback; the run's log still says which
  records were not written.
- The same step's artifact list now names `kdrant-transport-rest-jvm`, and gains `kdrant-otel`,
  `kdrant-migrate-jvm` and `kdrant-koog`, which had been missing since the step shipped.
- CI gained three jobs: the client contract from a `linuxX64` and a `macosArm64` binary, and the
  GraalVM native image. The two native jobs set `KDRANT_QDRANT_REQUIRED`, which turns the contract's
  skip into a failure, because a job that was meant to run it and silently skipped would report green
  for having proven nothing.

## [2.0.0] - 2026-07-31

Tier 5, complete, and the release the transport seam was built for. `kdrant-transport-grpc` is an
opt-in gRPC engine behind the same `QdrantClient`, and `kdrant-core` compiles for the JVM and eight
Kotlin/Native targets. Adding a second engine changed no line of `kdrant-core`.

Two things make this a major. `kdrant-core`'s JVM classes moved to `kdrant-core-jvm`, because the
module is multiplatform now: a Gradle build changes only the version number, a Maven build naming
`kdrant-core` has to move. And `ScrollRequest` and `SearchRequest` gained a `shardKey` parameter, which
changed their generated constructor and `copy`, so code that called `copy()` on either against a `1.x`
jar has to be recompiled. Source stays compatible. The multiplatform migration itself changed no public
API at all. See [STABILITY.md](STABILITY.md#upgrading-from-1x).

### Added

- **`kdrant-koog`** (M37), a new module: a [Koog](https://github.com/JetBrains/koog) document storage backed by
  Kdrant, so a Koog RAG agent can keep its documents in Qdrant. It implements Koog's search-side storage
  interfaces (`WriteStorage`, `LookupStorage`, `SearchStorage`, `DeletionStorage`) rather than
  `VectorStorageBackend`, which has no search method: Koog's own `EmbeddingStorage` ranks by streaming
  every stored document out of the backend and scoring in memory, and doing that through a vector
  database would mean paying for an index and then pulling the whole collection over the network on
  every query. Here Qdrant runs the search. The module depends only on Koog's stable `rag-base`, not on
  the `rag-vector` beta. Koog's `namespace` becomes a payload field and a filter, so one collection can
  hold several of them.
- Cluster and sharding (M32), the gap the migration guide used to name as having no Kdrant equivalent.
  `collectionClusterInfo(name)` reads how a collection's shards are spread across peers, including the
  transfers in flight; `updateCollectionCluster(name, operation)` moves, replicates, aborts or drops a
  shard; and `createShardKey` / `deleteShardKey` manage custom sharding keys. The placement calls return
  once the transfer is **accepted**, not once it has finished, which the KDoc says rather than leaving
  it to be discovered.
- `ShardKey` and `shardKey` on `search` and `scroll`, so a query that concerns one region or one tenant
  reads that key's shards instead of all of them. A numeric key stays a number on the wire; quoting it
  would make Qdrant read it as a different key.
- `ReplicaState` decodes an unrecognized state from a newer Qdrant to `UNKNOWN` rather than failing the
  whole cluster-info response, the same tolerance `CollectionStatus` already had.
- Formula reranking and MMR (M35), scoped in M16 and not shipped with it. `formula(expression)` rescores the
  candidates a `prefetch` produced with arithmetic over their score and payload: multiply by a
  popularity field, add a bonus for points matching a condition, decay by recency or by distance. The
  `Expression` AST covers Qdrant's full operator set, including the three decay curves and
  `geo_distance`. `mmr(diversity)` reranks a vector query for variety instead of letting ten results
  about the same thing crowd the top.
  Both are validated against Qdrant's published schema by the contract tests, and the bounds Qdrant
  documents (diversity in `0..1`, a positive decay scale, a midpoint in `0..1`) are checked where they
  are written rather than on the round trip.
- Shard-scope snapshots (M36), deferred out of M20 when snapshots first shipped: `createShardSnapshot`,
  `listShardSnapshots`, `deleteShardSnapshot`, `recoverShardSnapshot`, plus streaming
  `downloadShardSnapshot` and `uploadShardSnapshot`. On a sharded collection the existing
  whole-collection snapshot is every shard at once, which on a large collection is the difference
  between a backup that fits in a window and one that does not. Shard ids come from
  `collectionClusterInfo`.
- **`kdrant-transport-grpc`** (M31), the opt-in gRPC engine. `KdrantGrpc(host)` returns the same
  `QdrantClient` the REST factory does, over Qdrant's `Collections`, `Points`, `Snapshots` and `Health`
  services on port **6334**. REST stays the recommended engine; reach for this one when throughput or
  long-lived streaming is the bottleneck, which is the case the README used to concede to the official
  client. Nothing changes for a REST user: the module is separate, and a build that does not ask for it
  resolves no gRPC, no protobuf and no Netty.
  The stubs are generated from Qdrant's own `.proto` files, vendored verbatim at v1.18.2, rather than
  taken from `io.qdrant:client`. grpc-kotlin emits suspend functions and `Flow`s, which is the shape the
  transport seam already has, and generating decides the dependency set instead of inheriting a shaded
  Netty jar that is most of the official client's footprint.
- Both engines are held to one **shared client contract** (M31, `kdrant-testkit`), which runs the same 30
  behavioural tests against a real Qdrant over each protocol. The REST tests that came before it
  asserted HTTP bodies, which a gRPC engine cannot satisfy by construction.
- **`kdrant-core` is a Kotlin Multiplatform library** (M25). It builds for the JVM and for eight
  Kotlin/Native targets: `iosArm64`, `iosSimulatorArm64`, `iosX64`, `macosArm64`, `macosX64`,
  `linuxArm64`, `linuxX64` and `mingwX64`. Kotlin/JS is deliberately not among them: there is no JS
  engine, so the target would ship models with nothing to send them over, and its test tooling is the
  only npm dependency graph this repository would have. The models, DSLs, error hierarchy and client
  logic were already free of the JVM, which is what the transport seam was for, so the migration moved
  sources into `commonMain` and changed one declaration. The engines stay JVM-only, because Ktor CIO and
  grpc-java are.
- A `commonTest` suite that runs on every target, covering the places a platform could actually
  differ: the hand-written serializers, the uint64 point id, integer payload values above 2^53, and the
  config's validation.

### Changed

- **`kdrant-core`'s artifact layout changed with the multiplatform move.** The `kdrant-core` coordinate
  now carries Gradle module metadata and the JVM classes live in `kdrant-core-jvm`. A Gradle build
  resolves the right variant from the same coordinate and needs no change; a Maven build names the
  artifact directly and must move to `kdrant-core-jvm`, which the BOM now constrains as well. The
  migration changed no public API: the `*.api` dump is identical either side of it.
- The default dispatcher is platform-dependent, and is the one declaration the migration had to split.
  It stays `Dispatchers.IO` on the JVM. On Kotlin/Native it is `Dispatchers.Default`, because the
  coroutines library still keeps its native IO dispatcher internal. Passing your own dispatcher works
  as before, everywhere.
- Releases are built on macOS. Only a macOS host can compile the Apple targets, so a Linux runner would
  publish a release quietly missing its iOS and macOS klibs.
- `kdrant-core`'s `-javadoc.jar` holds Dokka's HTML output rather than Javadoc HTML: the Dokka Javadoc
  generator refuses a multiplatform project. Maven Central requires the jar to exist rather than to be
  Javadoc, and HTML is what a Kotlin reader wants.
- Fourteen `QdrantTransport` operations have no gRPC equivalent, because the seam was shaped by
  Qdrant's REST API and Qdrant serves these over HTTP only: `telemetry`, `metrics`, `listIssues`,
  `clearIssues`, `recoverSnapshot`, the snapshot and storage-snapshot transfers, and the six
  shard-scope snapshot operations. On the
  gRPC engine each throws an `UnsupportedOperationException` naming the operation and pointing at REST,
  rather than degrading quietly. A snapshot download that returns nothing is a backup that does not
  exist. The REST engine is unchanged.


- Releases publish to Maven Central only. The secondary publication to GitHub Packages is gone: it
  carried the same artifacts to a registry that requires authentication even for public packages, so it
  was a second place to keep in sync and no second way for anyone to depend on Kdrant. Versions up to
  and including `1.2.0` remain on GitHub Packages and are not withdrawn.

### Internal

- Release notes are extracted from this file by the release workflow rather than written by hand. A
  release body composed separately is a second copy of what the changelog owns, and the two eventually
  disagree; derived from here it cannot. The workflow fails the release if the tag has no section.
- Every published jar is recorded as a linked artifact, so the repository's Packages panel names what it
  built and where it went. Metadata, not a distribution channel: nothing is hosted there.
- The set of artifacts the provenance attestation covers is derived from the build instead of listed in
  the workflow. A hardcoded list stops covering a module the day one is added and nothing goes red,
  which is what happened when the gRPC engine arrived.

## [1.2.0] - 2026-07-31

Tier 6, complete. The framework adapters honour metadata filters, deployment scripts get
`ensureCollection`, an ordered `scroll` and `batchUpdate`, observability ships instead of being
reachable by hand, the wire format is held to Qdrant's own schema by contract tests, and switching
from the official client has a guide and measured numbers behind it.

**Upgrading is a recompile, not a jar swap.** `apiCheck` reads this release as additive, but new members
on `QdrantClient` and `QdrantTransport` break a class that implemented them against `1.1.0`, and the
fields added to `CollectionInfo`, `ScrollRequest` and `Record` change their generated `copy`. Source
stays compatible; see [STABILITY.md](STABILITY.md#what-may-still-change-in-a-minor).

### Added

- Metadata-filter translation for the framework adapters (M26). `kdrant-spring-ai` and `kdrant-langchain4j`
  used to throw on any filter expression, which meant a filtered RAG application was not the drop-in swap
  the modules advertised. Both now translate their framework's filter model into Kdrant's:
  `Filter.Expression.toKdrantFilter()` for Spring AI and `Filter.toKdrantFilter()` for LangChain4j, wired
  into `similaritySearch`, `VectorStore.delete(Expression)` and `EmbeddingStore.search`. Boolean chains
  flatten into a single `must` / `should` clause, comparisons pick Qdrant's numeric or RFC 3339 `range`
  variant from the value's runtime type, and Spring AI's `IS NULL` maps to `is_empty` (which, unlike
  Qdrant's `is_null`, also covers a missing key). A value Qdrant cannot express is rejected with an
  `IllegalArgumentException` rather than dropped, so a filter never silently widens a result set.
- `SearchBuilder.filter(Filter)` and `PrefetchBuilder.filter(Filter)`, plus
  `QdrantClient.delete(name, selector, wait)` — the entry points a translator needs to pass an
  already-built filter, alongside the existing DSL forms.
- `ensureCollection(name) { ... }` (M27): creates the collection if it is missing and otherwise checks
  that the one already there has the dense vector names, sizes and distances, and the sparse vector
  names, that were asked for. Returns whether it created the collection, absorbs a create that lost a
  race to another process, and fails loudly on a mismatch rather than leaving an application to
  discover the wrong vector size on its first upsert. Everything the server defaults (HNSW, optimizers,
  quantization) is deliberately not compared.
- The enriched `getCollection` read-back that check reads: `CollectionInfo.config` (vectors, sparse
  vectors, shard number, replication factor, on-disk payload) and `CollectionInfo.payloadSchema`. An
  index type a future Qdrant adds is kept as its wire string rather than failing the whole response.
- An ordered `scroll` (M27): `scroll("docs") { orderBy("ts", Direction.DESC) }`, plus `orderByDatetime`
  for RFC 3339 keys, `startFrom` to resume a partly consumed pass, and `Record.orderValue`. Qdrant
  returns no page cursor for an ordered scroll, so the client pages on the order value and drops the
  points a page repeats at the boundary; each point is still emitted exactly once. A scroll that cannot
  advance — more points tied on one order value than fit in a page — fails with a message saying so
  instead of silently truncating.
- `batchUpdate(name, wait) { ... }` (M27): one request applying an ordered, mixed sequence of point,
  vector and payload operations. Ordered but **not** transactional: a later operation sees the effect of
  an earlier one, but a failure part-way through leaves the earlier operations applied.
- `ScrollBuilder.filter(Filter)`, matching the search builders.

- **`kdrant-micrometer`** (M28), a new module: `configureClient = { kdrantMetrics(registry) }` times every
  request as `kdrant.requests`, tagged with the operation, HTTP method, status and outcome. The operation
  tag is the route template, not the URL — collection, field and snapshot names become placeholders, so a
  deployment with thousands of collections does not become thousands of time series.
- `X-Request-Id` correlation (M28): `Kdrant(host, requestId = { ... })` sets the header from the caller's
  own trace id, so a Kdrant call can be followed into Qdrant's logs. Off by default, since sending a new
  header on every request would change the bytes on the wire for everyone.
- Connection-pool settings on the REST engine factory (M28): `maxConnectionsPerRoute` and `keepAliveTime`
  are parameters of `Kdrant(...)`, not of `KdrantConfig`, which stays transport-neutral. This is where the
  pool settings declined on `KdrantConfig` land.

- Contract tests against Qdrant's OpenAPI schema (M29). Every request body the REST engine builds is
  captured from a real client call and validated against the schema Qdrant publishes for that endpoint,
  with unknown properties treated as failures. Qdrant's document is vendored under
  `kdrant-transport-rest/src/test/resources` and pinned to the version the CI matrix runs against, so
  refreshing it is how a wire change that would otherwise pass silently becomes a failing build.
- Kover coverage (M29), which the Kotlin 2.4 incompatibility had deferred. `./gradlew koverHtmlReport`
  covers the six published modules; CI runs it on JDK 17 and enforces a 75% line floor — a floor to
  catch a module arriving untested, not a number to inch towards. Current line coverage is 82.8%.
- SLSA build provenance on release (M29): the release workflow assembles the jars, attests them with
  `actions/attest-build-provenance`, and only then publishes, so the attestation covers the exact files
  that reach Maven Central and GitHub Packages.
- A [migration guide from `io.qdrant:client`](docs/migrating-from-qdrant-client.md) (M30), mapping the
  official client operation by operation, with the differences that actually bite: the port, the
  `ListenableFuture`-to-`suspend` shift, protobuf builders against the DSL, and where the official
  client is still the right tool.
- A dispatchable `Benchmarks` workflow (M30) that runs the JMH harness against a chosen Qdrant image on
  a clean runner and uploads the results, and the first
  [measured numbers](benchmarks/README.md#measured-latency) from it: `search` p50 1.97 ms / p99
  5.40 ms, `upsert` p50 3.37 ms / p99 9.81 ms against Qdrant `v1.18.2`. Published with the conditions
  they were taken under, including the ones that make them a floor rather than a capacity figure: no
  network between client and server, a 1 000-point collection, and no concurrency.
- The design rationale in [STABILITY.md](STABILITY.md) (M30) now states what a `1.x` upgrade actually
  guarantees: `QdrantClient` and `QdrantTransport` are interfaces to call rather than implement, and a
  field added to a public data class changes its generated `copy`, so a minor is a recompile rather
  than a jar swap.

### Fixed

- `Direction` now serializes as Qdrant's lowercase `asc` / `desc`. It was only ever written through the
  hand-rolled query serializer, which spelled it correctly, so no shipped request was affected; the enum
  itself would have sent `ASC` the moment anything else serialized it.

### Internal

- ktlint `12.1.2` → `14.2.0`. Version 14 turns on `class-signature` and `function-signature`, which
  collapse a multi-line parameter list onto one line and push the supertype onto its own; both are
  disabled in `.editorconfig`, for the same reason the codebase picked `intellij_idea` over
  `ktlint_official` in the first place. Two files were rewritten before the rules were turned off.
- detekt's `LongParameterList.functionThreshold` raised from 8 to 12. The `Kdrant(...)` factory is a
  settings surface like `KdrantConfig`, where every parameter past `port` is an independently defaulted
  option, so the two now get the same allowance.

## [1.1.0] - 2026-07-20

### Changed

- **`kdrant-spring-ai` now targets Spring AI `2.0`** (was `1.0`) and **`kdrant-spring-boot-starter` now
  targets Spring Boot `4.1`** (was `3.4`). Kdrant's own public API is unchanged (the `*.api` dumps are
  identical and all adapter tests pass against the new majors), but these two adapter modules now require
  the newer framework generation (Spring Framework 7 / Jakarta EE 11 for the starter). Applications still
  on Spring AI 1.x or Spring Boot 3.x should pin those modules to `1.0.0` until they upgrade. `kdrant-core`
  and `kdrant-transport-rest` are unaffected.
- **`kdrant-langchain4j` now builds against LangChain4j `1.18.0`** (was `1.0.0`) — a backwards-compatible
  minor upgrade.

### Internal

- Toolchain & tooling: Kotlin `2.4.10`, Gradle `9.6.1`, kotest `6.2.2`, plus assorted minor/patch dependency
  bumps; CI actions run on Node 24. The Kotlin modules now compile with `allWarningsAsErrors`, so any
  compiler deprecation fails the build — keeping the code warning-clean across future dependency upgrades.

## [1.0.0] - 2026-07-20

Kdrant's `1.0`: the REST client is feature-complete and its public API is now stable under Semantic
Versioning — see [STABILITY.md](STABILITY.md). On top of `0.2.0` (M10–M18), this release adds M19–M24
(aliases, snapshots, service/analytics endpoints, granular transport & observability, a no-boxing hot
path, quality/CI hardening, the Spring Boot / Spring AI / LangChain4j integrations, and the `catching`
helper).

### Added
- Aliases (M19): `updateAliases { createAlias(collection, alias); deleteAlias(alias); renameAlias(from, to) }`,
  applied by the server as one atomic batch — the primitive behind zero-downtime reindexing (build a new
  collection, then swap the alias in a single step). Plus `listAliases()` and `listCollectionAliases(name)`.
- Service & health endpoints (M19): `healthz()` / `readyz()` / `livez()` (Kubernetes-style probes that return
  a `Boolean` and never throw on a not-ready status), `listCollections()`, `telemetry()` and `listIssues()`
  (raw JSON, since the shape is server-version-specific), `clearIssues()`, and `metrics()` (Prometheus
  text-exposition format).
- Analytics (M19): `facet(name, key, limit, exact) { filter }` — distinct payload-value counts (a histogram
  over a key) — and the distance-matrix endpoints `searchMatrixPairs(name) { sample; limit; using; filter }`
  and `searchMatrixOffsets(...)` (explicit edge-list and sparse-coordinate forms) for clustering/visualization.
- Snapshots & backup/restore (M20): `createSnapshot` / `listSnapshots` / `deleteSnapshot` /
  `recoverSnapshot(location, priority, checksum)` for a collection, plus `createStorageSnapshot` /
  `listStorageSnapshots` / `deleteStorageSnapshot` for the whole storage. Binary transfer is streamed, so a
  multi-GB backup is never buffered in memory: `downloadSnapshot(...)` / `downloadStorageSnapshot(...)` return
  a cold `Flow<ByteArray>`, and `uploadSnapshot(name, data: Flow<ByteArray>, ...)` streams a snapshot file back
  as a multipart upload. `SnapshotPriority` (`NO_SYNC` / `SNAPSHOT` / `REPLICA`) sets the source of truth when
  recovering into a replicated collection. Note: unlike the mutation `wait` flags, snapshot `wait` defaults to
  `true`, matching the Qdrant server default.
- Granular transport & observability (M21): a `configureClient` escape hatch on the `Kdrant(...)` factory
  (an `HttpClientConfig<*>` hook to install your own plugins — metrics, tracing — tune the CIO engine, or
  override any default); `connectTimeout` / `socketTimeout` on the client config; and optional
  request/response logging via `logLevel = LogLevel.…`, which always redacts the `api-key` header so the
  key never reaches the logs.
- Streaming ingest (M21): `upsert(name, points: Flow<PointStruct>)` and `upsert(name, points: Sequence<PointStruct>)`
  — ingest a large or unbounded source without materializing it all in memory; the engine chunks it by the
  configured batch size (sequential, not atomic across chunks, like the DSL `upsert`).
- Ergonomics (M24): `catching { … }` — a coroutine-safe `runCatching` that returns `Result<T>` but re-throws
  `CancellationException` instead of trapping it. The exception-based API stays the primary style.
- No-boxing hot path (M21): the DSL `vector(f1, f2, …)` / `vector(*floatArray)` (upsert) and `query(f1, f2, …)`
  (search) now keep the values in a `FloatArray` and serialize it directly, avoiding a boxed `Float` per element
  (`VectorData.DenseArray` / `QueryInterface.VectorArray`). Upsert batching is byte-aware: a batch is bounded by
  both the point count and a serialized-size cap (`maxUpsertBytes`, default ~30 MiB), so Qdrant's ~32 MiB REST
  limit is respected even for high-dimensional vectors.

## [0.2.0] - 2026-07-20

### Fixed
- **delete-by-filter data loss**: a delete whose filter clauses were all empty (e.g.
  `delete(c) { must { } }`, or `must { if (cond) … }` where `cond` is false at runtime) is no longer
  sent as a match-all filter that would delete every point in the collection. Empty clause blocks now
  normalize away, and delete-by-filter rejects an all-empty filter before issuing any request.
- `collectionExists` now returns `false` on a `404` instead of throwing, matching its documented contract.
- `KdrantException.CollectionNotFound` now carries the server's error message when the server provides one.

### Security
- The client rejects a configuration that sets an `apiKey` without `useTls`, so an API key is never
  sent over plaintext HTTP.

### Added
- Collection config tuning: `updateCollection { optimizers = …; hnsw = …; quantization = … }` (PATCH),
  and `optimizers` / `quantization` (`QuantizationConfig.Scalar` / `.Binary`) on `createCollection`.
- Payload field indexes (`createPayloadIndex(field, PayloadSchemaType.KEYWORD)` / `deletePayloadIndex`), so
  filtering on a field scales instead of doing a full scan; and payload mutations `setPayload` /
  `overwritePayload` / `deletePayload` / `clearPayload` over a points-or-filter selector.
- Vector mutations: `updateVectors` (write new vectors to existing points, keeping payload) and
  `deleteVectors` (remove named vectors from the selected points).
- Advanced retrieval queries on `search`: `recommend { positive(...); negative(...); strategy = ... }`,
  `discover { target(...); context(...) }`, and `context { pair(...) }`. Examples (`VectorInput`) accept a
  dense/sparse vector or a point id.
- Batch and grouped search: `searchBatch { search { } … }` (several searches in one round-trip, hits per
  search) and `searchGroups(groupBy = …) { }` returning `List<PointGroup>`.
- Sparse & multi-vectors: `VectorData.Sparse` / `MultiDense`, `sparseVector(name) { modifier = Modifier.IDF }`
  and per-vector `multivector` in `createCollection`, and `querySparse(...)` / `queryMulti(...)` — enabling
  true dense+sparse hybrid search combined with M14 fusion. Response decoding now degrades an unknown vector
  shape to `VectorData.Raw` instead of failing the whole response.
- Modern `/points/query` search: a polymorphic `query` (nearest by vector or by point id, `orderBy`,
  `sample`), nestable `prefetch { }` sub-requests, and hybrid-search fusion (`rrf(k, weights)` / `dbsf()`),
  plus `lookupFrom` for cross-collection id lookups. The previous `query(vector)` call is unchanged.
- Typed payload access: `kdrantJson` (public default `Json`), `ScoredPoint.payloadAs<T>()` /
  `Record.payloadAs<T>()`, and `QdrantClient.searchAs<T>(): List<Hit<T>>` to decode hit payloads
  straight into your own types.
- Collection conveniences: `getCollectionOrNull`, race-tolerant `createCollectionIfNotExists(...): Boolean`,
  and a `createCollection(name, size, distance = COSINE)` shorthand.
- `PayloadBuilder` index-assignment sugar: `payload["key"] = value` (`operator set`, accepts `null`).
- Automatic retries with exponential backoff + jitter for transient failures (HTTP 429/502/503/504 and
  transient I/O errors), honoring the server's `Retry-After` header. Tunable via `maxRetries`,
  `retryBaseDelay`, and `retryMaxDelay` on the client config (`maxRetries = 0` disables retries).
- Finer error taxonomy: `KdrantException.RateLimited` (429, carrying `Retry-After`), `ServiceUnavailable`
  (503), `ServerError` (other 5xx), and `AlreadyExists` (409).
- Client-side validation of collection parameters: vector `size`, `shardNumber`, and `replicationFactor`
  must be positive, with error messages that echo the received value.
- `kdrant-bom` — a Bill of Materials module to keep `kdrant-core` and `kdrant-transport-rest` on one
  aligned version.

### Changed
- Server errors (HTTP 5xx other than 503) now surface as `KdrantException.ServerError` instead of
  `Transport`, which is now reserved for connection-level I/O failures. HTTP `408` maps to `Timeout`
  and `409` to `AlreadyExists`.
- `local.properties` is no longer tracked in version control.

## [0.1.0] - 2026-07-10

### Added
- Coroutine-first `QdrantClient` with a pluggable `QdrantTransport` seam and a default REST/Ktor
  engine.
- Collection operations: `createCollection` (DSL) and `deleteCollection`.
- `upsert` DSL supporting dense and named vectors, heterogeneous payloads, and automatic batching
  under the REST request-size limit.
- `search` (nearest-vector query over the unified query API) with a DSL for the query vector,
  filter, limit, payload projection, and search params.
- `scroll` exposed as a cold `Flow<Record>` that transparently follows the pagination cursor.
- `delete` by point ids or by filter.
- Collection introspection: `collectionExists` and `getCollection` (status and point counts).
- `count` (optionally filtered) and `retrieve` points by id.
- Complete filter DSL: `must` / `should` / `mustNot` / `minShould` with every Qdrant condition type
  (match/any/except/text, numeric and datetime ranges, `values_count`, geo box/radius/polygon,
  `is_empty` / `is_null`, `has_id`, `has_vector`, per-element `nested`, and recursive sub-filters).
- Typed error hierarchy `KdrantException`.

[Unreleased]: https://github.com/NaCode-Studios/Kdrant/compare/v2.4.0...HEAD
[2.4.0]: https://github.com/NaCode-Studios/Kdrant/compare/v2.3.0...v2.4.0
[2.3.0]: https://github.com/NaCode-Studios/Kdrant/compare/v2.2.0...v2.3.0
[2.2.0]: https://github.com/NaCode-Studios/Kdrant/compare/v2.1.0...v2.2.0
[2.1.0]: https://github.com/NaCode-Studios/Kdrant/compare/v2.0.0...v2.1.0
[2.0.0]: https://github.com/NaCode-Studios/Kdrant/compare/v1.2.0...v2.0.0
[1.2.0]: https://github.com/NaCode-Studios/Kdrant/compare/v1.1.0...v1.2.0
[1.1.0]: https://github.com/NaCode-Studios/Kdrant/compare/v1.0.0...v1.1.0
[1.0.0]: https://github.com/NaCode-Studios/Kdrant/compare/v0.2.0...v1.0.0
[0.2.0]: https://github.com/NaCode-Studios/Kdrant/compare/v0.1.0...v0.2.0
[0.1.0]: https://github.com/NaCode-Studios/Kdrant/releases/tag/v0.1.0
