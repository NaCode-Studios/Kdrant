# Kdrant benchmarks

JMH latency benchmarks against a real Qdrant: `upsert` and `search`, the same operations through the official
Java client, and what a tenant index is worth.

```bash
# Start Qdrant (or point QDRANT_HOST / QDRANT_PORT / QDRANT_GRPC_PORT at an existing one)
docker run -p 6333:6333 -p 6334:6334 qdrant/qdrant:v1.21.0

./gradlew :benchmarks:jmh
./gradlew :benchmarks:jmh -Pjmh.includes=OfficialClientComparison   # one of them
```

A run on a laptop is good for finding out why something is slow. The latencies below do not come from one.

## Where the numbers come from

Every latency here comes from [run 51583325567](https://github.com/NaCode-Studios/Kdrant/actions/runs/51583325567)
of the [`Benchmarks` workflow](../.github/workflows/benchmarks.yml), against Qdrant `v1.21.0`.
[`baseline.json`](baseline.json) holds it: the commit, the Qdrant image, and what each machine measured. The
workflow is started by hand. It runs the harness on ten GitHub runners, each with a Qdrant of its own, and a figure
is the median of the ten.

It takes ten because runners differ. In this run the same search through the official client took 0.27 ms on the
fastest and 0.59 ms on the slowest.

### Has something become slower

Dispatch the workflow on the branch. Its last job compares the run with `baseline.json` and writes a table to
the summary of the run, with every operation that left its band marked as moved. It reports and does not fail.

It does not compare milliseconds, because a run that was given faster runners would look like an improvement.
Two runs on 2026-12-24 had the official client 25% apart, and nothing had changed in it. So every time is divided
by what the official client needed on the same machine, taken as the geometric mean of its four operations, and
the comparison is between those.

The band is measured, and each operation has its own. The ten machines of a run are split into two groups of
five in every possible way. Each split is two runs that differ in nothing but the machines, so the widest gap
between the medians of any two such groups is how far two runs of the same code can land from each other. The
comparison takes the wider of the baseline's band and the new run's. In the baseline most are
between 1% and 21%. The 500-point upserts over gRPC are the exception, at 36% for the official client and 45% for
Kdrant, so a change there has to be large to be seen.

The official client is the yardstick, so an upgrade of it can move every row of Kdrant the same way, and an
upgrade of Qdrant may do the same. Take a new baseline with such an upgrade.

A machine fails when a benchmark throws or a download does, and the comparison waits for all ten. Run the failed
job again from the page of the run.

### Accepting a new baseline

When a change is meant to stay, download the `baseline` artifact of its run, put it in place of
`benchmarks/baseline.json` and commit it with the change. The file names its own run, so nothing has to be
copied by hand. The tables below come from the same run and move with it.

## Kdrant against the official Java client

`OfficialClientComparisonBenchmark` runs Kdrant and `io.qdrant:client` in the same JVM, against the same server
and the same collection. The official client speaks gRPC and nothing else. Kdrant speaks REST by default and
gRPC with `kdrant-transport-grpc`, so it has two columns, and the one to hold against the official client is the
second.

### The results

Median latency over 2 000 points of 384 dimensions: top 10, batches of 10 queries and of 500 points, scroll pages
of 256.

| | Kdrant, REST | Kdrant, gRPC | Official client, gRPC |
| --- | --- | --- | --- |
| Single search | 0.72 ms | 0.50 ms | 0.43 ms |
| Batch search, 10 queries | 1.87 ms | 1.02 ms | 0.95 ms |
| Upsert, 500 points | 34.4 ms | 10.6 ms | 7.69 ms |
| Full scroll, 2 000 points | 8.18 ms | 5.84 ms | 6.27 ms |

Taken machine by machine, the median of the ten says this:

- Over REST Kdrant takes 1.7 times as long as the official client on a search, 1.9 times on a batch of searches,
  1.4 times on a scroll and 5 times on the upsert. Most of that is the price of JSON, since the same client is
  close over gRPC. The upsert pays most because it is nearly all numbers, and as text they are about 2.3 MB where
  protobuf needs 0.8.
- Over gRPC a scroll is a draw, a batch of searches takes 8% longer, a search 15% and the upsert 38%. Part of the
  last one is an extra request: Kdrant sends 256 points at a time unless `upsertBatchSize` says otherwise, and the
  official client was given all 500 at once.

If a hot path is latency-sensitive, or an ingest is large, use `kdrant-transport-grpc`. It is the same
`QdrantClient`. The [engine comparison](../README.md#choosing-an-engine) has the reasons to stay on REST.

## Multi-tenancy: what a tenant index is worth

Two collections hold the same 20 000 points of 768 dimensions, 400 for each of 50 tenants. Both index the tenant
key. One passes `isTenant = true`, so that Qdrant keeps the points of a tenant together, and the other indexes the
key as an ordinary keyword.

| | p50 | p90 | p99 |
| --- | --- | --- | --- |
| One tenant, `isTenant = true` | 0.76 ms | 0.83 ms | 1.20 ms |
| One tenant, plain keyword index | 0.76 ms | 0.84 ms | 1.13 ms |
| No filter, whole collection | 1.10 ms | 1.31 ms | 1.88 ms |

At this size the flag makes no difference that ten machines can see. The two filtered searches are within 4% of
each other at the median on every machine, and which one is ahead changes from one machine to the next. Twenty
thousand points leave little to bring together, so measure at your own size before choosing between one collection
per tenant and one collection with a tenant index.

Either filter makes the search faster. Ranking the whole collection takes 1.4 times as long as ranking the 400
points of one tenant, because Qdrant finds those through the payload index.

## Recall: what an index setting costs in answers

Recall@10 is the share of the true ten nearest points that the index found. Every row is the same 20 000
points of 384 dimensions and the same 200 queries, on Qdrant `v1.21.0`. The run is
`./gradlew :benchmarks:recallStudy` with the seed in
[`RecallStudy.kt`](src/jmh/kotlin/dev/kdrant/benchmark/RecallStudy.kt), last made on 2026-12-23.

| Index | Search | recall@10 | worst query |
| --- | --- | --- | --- |
| `m = 16`, the default | `hnswEf = 16` | 99.4% | 90.0% |
| `m = 16`, the default | as it comes | 100.0% | 100.0% |
| `m = 4` | `hnswEf = 16` | 92.8% | 0.0% |
| `m = 4` | as it comes | 99.7% | 90.0% |
| `m = 16`, scalar quantization | as it comes | 96.9% | 80.0% |
| `m = 16`, scalar quantization | `rescore = true, oversampling = 2.0` | 100.0% | 100.0% |
| `m = 16`, 4-bit turbo quantization | as it comes | 94.3% | 80.0% |
| `m = 16`, 4-bit turbo quantization | `rescore = true, oversampling = 2.0` | 100.0% | 100.0% |
| `m = 16`, binary quantization | as it comes | 63.4% | 30.0% |
| `m = 16`, binary quantization | `rescore = true, oversampling = 2.0` | 86.9% | 60.0% |
| `m = 16`, binary quantization | `rescore = true, oversampling = 4.0` | 98.3% | 80.0% |

Quantization costs answers until the search oversamples, and `rescore` without `oversampling` changes
nothing here: it puts the ten hits already chosen in a better order and cannot bring in an eleventh. With
twice the candidates, scalar and 4-bit turbo find everything the full vectors find. Binary needs four times
as many and still misses some.

Read the last column before the average. A graph with `m = 4` searched at `hnswEf = 16` averages 92.8%, and
one query in that sample found none of its ten neighbours.

These points are synthetic: 200 clusters in 32 dimensions, projected into 384 with noise, so that they have
the neighbourhoods an embedding has. Your own data will give other numbers, and `kdrant recall` or
`measureRecall` will tell you which. The collections are held to one segment each.

Recall also moves between runs, because Qdrant builds the graph on several threads. Over four of them the first
binary row went from 63.0% to 74.3%, the second from 86.9% to 92.4% and the `m = 4`, `hnswEf = 16` row from 92.3%
to 96.3%. The others stayed within a point. A recall does not depend on how fast the machine is, so this one came
from a developer's and not from the workflow.

## Measured latency

One vector of 768 dimensions per point, cosine distance, a collection of 1 000 points, JDK 17, and Qdrant in a
container beside the client.

| | p50 | p90 | p99 |
| --- | --- | --- | --- |
| `search`, top 10 of 1 000 points | 0.74 ms | 0.80 ms | 1.04 ms |
| `upsert`, one point, `wait = true` | 0.92 ms | 1.71 ms | 5.84 ms |

There is no network in these figures, so they are the cost of the client and of a loopback round trip: add your
own. A thousand points are few enough that the index has almost nothing to do, which makes the search a floor.
Every benchmark here runs one operation at a time, so none of them says how much either client carries at once.
