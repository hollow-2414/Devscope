# Stage 5C-G — End-to-End Query Performance Validation

## Scope and provenance

This benchmark measures the current row-native `EvidenceQueryService` end to end: segment-file reads, payload decoding, index snapshot selection, filtering, pin leasing, result construction, pagination, and bundle replay.

The repository has no Git metadata and contains no saved pre-Stage-5C-F `EvidenceQueryService` source. A reliable pre-migration implementation could not be reconstructed. No synthetic compatibility-object reconstruction is presented as an authoritative baseline; therefore this run provides current-production measurements and a baseline-gap report, not a before/after comparison.

## Environment and procedure

- Host: Windows, native local filesystem.
- Available runtime: Java 24.0.1 (`java -version`); a native JDK 21 executable was not available on this host. The harness was compiled with `--release 21`, but execution was on JDK 24. This is an evidence limitation.
- JVM: `-Xms1g -Xmx1g -XX:+UseG1GC`.
- Fresh JVM: two independent processes per size/shape combination.
- Sizes: 10,000; 25,000; 50,000; 100,000 events.
- Shapes:
  - `minimal`: event IDs and service are populated; optional trace/transaction/correlation/entity dimensions are absent.
  - `duplicate`: event IDs are unique but all secondary identifiers repeat in 100-value groups.
  - `full-unique`: all supported secondary identifiers are unique per event.
- Each process writes one sealed `.dse` segment, recovers it, rebuilds the index, constructs the real query service, warms each query 10 times, then measures 20 repetitions.
- Query cases: no filter, event ID, bundle ID, trace ID, transaction ID, correlation ID, entity type, entity ID, event type, service name, time range, combined filters, five-page cursor pagination, and bundle replay.
- Construction/recovery is excluded from query timings. Recovery time is reported separately.
- Per-query allocation uses `com.sun.management.ThreadMXBean` when available. GC counts/times come from `GarbageCollectorMXBean`. Heap values are coarse process used-heap observations and are not dominator-analysis measurements.
- p95/p99 are order statistics over only 20 measured samples per query case; they are directional, not production SLO evidence.

## Artifacts

- Harness: `EvidenceQueryServiceEndToEndBench.java`
- Raw output: `scratch/bench/query-e2e-raw/run-<entries>-<shape>-<rep>.csv`
- Consolidated two-run medians: `scratch/bench/query-e2e-summary.csv`

The raw files contain every size, shape, query type, repetition, p50/p95/p99, mean, allocation, GC, checksum, heap observation, and recovery time.

## Representative current-implementation medians

Values below are nanoseconds unless noted; allocation is bytes/query. These are medians of the two fresh-JVM repetitions.

| Size | Shape | Event-ID p50 | All-events p50 | Pagination p50 | Replay p50 | Replay allocation |
|---:|---|---:|---:|---:|---:|---:|
| 10k | minimal | 408,000 | 18,553,600 | 90,671,750 | 436,300 | 21,736 |
| 10k | duplicate | 317,800 | 13,557,900 | 107,079,350 | 50,178,650 | 1,935,160 |
| 10k | full-unique | 319,200 | 12,983,950 | 101,910,650 | 47,240,650 | 1,942,012 |
| 25k | minimal | 341,000 | 17,664,100 | 102,290,850 | 560,650 | 21,900 |
| 25k | duplicate | 399,550 | 15,728,000 | 65,749,900 | 68,205,950 | 4,819,428 |
| 25k | full-unique | 374,750 | 13,321,050 | 62,329,200 | 67,984,350 | 4,813,978 |
| 50k | minimal | 467,400 | 16,513,650 | 69,965,200 | 276,200 | 21,688 |
| 50k | duplicate | 323,700 | 12,400,200 | 79,710,100 | 162,209,450 | 9,611,136 |
| 50k | full-unique | 351,750 | 12,518,050 | 67,624,450 | 146,441,800 | 9,614,432 |
| 100k | minimal | 349,400 | 14,849,150 | 65,648,900 | 330,950 | 21,648 |
| 100k | duplicate | 298,300 | 12,221,700 | 68,480,150 | 284,807,700 | 19,192,396 |
| 100k | full-unique | 488,100 | 16,696,350 | 86,178,600 | 375,974,700 | 19,192,392 |

The complete query-by-query table is in `query-e2e-summary.csv`; raw p95/p99, allocation, GC, heap, and recovery columns are retained there.

## Findings

1. No measured before/after claim is possible because the pre-Stage-5C-F source revision is unavailable.
2. Row-native lookup cases (event ID and other selective dimensions) generally allocate about 21–22 KB/query in this harness. Broad scans, pagination, and replay allocate substantially more because they decode and materialize returned events.
3. Five-page pagination allocates approximately 5–6.8 MB/query in the tested setup; bundle replay scales with the number of events in the selected bundle and reaches about 19 MB/query at 100k in the repeated/full-unique shapes.
4. Broad scans and pagination show substantial run-to-run and tail variation. The two repetitions are insufficient to establish stable p95/p99 production behavior.
5. The measurements do not isolate index selection from filesystem and JSON decode costs; they intentionally represent complete `EvidenceQueryService` behavior.
6. No conclusion about improvement versus pre-Stage-5C-F, or about retaining the migration on performance grounds alone, is justified from this run. The current implementation remains functionally covered by the existing 74-test native-JDK verification, but this benchmark itself was run on JDK 24 because JDK 21 was unavailable.

## Evidence gaps

- A checked-out pre-Stage-5C-F revision is required for an authoritative comparison.
- Native JDK 21 execution is required to satisfy the requested runtime condition.
- At least 5–10 fresh repetitions and a longer measurement phase are needed for stable p95/p99 and GC conclusions.
- Allocation and heap figures should be corroborated with a profiler/JFR or heap dump before making optimization decisions.

No production source, test, POM, dependency, storage format, or query behavior was modified.
