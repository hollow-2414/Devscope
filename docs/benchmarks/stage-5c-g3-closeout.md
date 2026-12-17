# Stage 5C-G Benchmark Closeout

**Stage:** 5C-G
**Status:** CONDITIONALLY ACCEPTED — CLOSED

## Objective and scope

Stage 5C-G established a current end-to-end performance reference for the row-native `EvidenceQueryService`. The benchmark measured real segment reads, payload decoding, snapshot selection, filtering, pin leasing, result materialization, pagination, and bundle replay.

The benchmark reused one prepared service within each fresh JVM. Results are repeated-query measurements with potentially warmed filesystem caches, not cold-start measurements.

## Execution and validation

- Dataset sizes: 10,000; 25,000; 50,000; 100,000 events.
- Dataset shapes: `minimal`, `duplicate`, `full-unique`.
- Repetitions: five independent fresh JVM processes per size/shape.
- JVM: Microsoft OpenJDK 21.0.12, `-Xms1g -Xmx1g -XX:+UseG1GC`.
- Process result: 60 `SUCCESS`, 0 `FAILED`, 0 `RUNNING`, 0 `NOT_RUN`.
- Applicable phases: 720.
- Raw latency samples: 720,000.
- Warmups: 10 per applicable phase.
- Measured samples: 1,000 per applicable phase.
- All process CSVs and latency files passed `validate-full-process.ps1`.
- Checksums and raw latency-file counts were consistent.

The benchmark includes `firstPage` (one page, maximum 50 results), event-ID and secondary-index queries, combined filters, five-page pagination sequences, and complete bundle replay operations.

## Representative measured results

The following are medians across the five repetitions at 100,000 events. Latencies are milliseconds; allocation is bytes per query.

| Shape | Query | p50 | p95 | p99 | Allocation |
|---|---|---:|---:|---:|---:|
| Minimal | firstPage | 5.76 | 8.16 | 9.77 | 1.27 MB |
| Duplicate | firstPage | 5.97 | 9.17 | 12.79 | 1.38 MB |
| Full-unique | firstPage | 6.68 | 10.89 | 14.23 | 1.38 MB |
| Minimal | eventId | 0.128 | 0.211 | 0.261 | 19.6 KB |
| Duplicate | eventId | 0.127 | 0.207 | 0.261 | 21.6 KB |
| Full-unique | eventId | 0.135 | 0.293 | 0.614 | 21.7 KB |
| Minimal | pagination | 28.19 | 33.64 | 48.70 | 6.35 MB |
| Duplicate | pagination | 32.71 | 46.11 | 69.58 | 6.87 MB |
| Full-unique | pagination | 33.15 | 43.45 | 55.48 | 6.88 MB |
| Minimal | bundle replay | 0.24 | 0.35 | 0.43 | 30 KB |
| Duplicate | bundle replay | 130.76 | 176.44 | 211.78 | 19.45 MB |
| Full-unique | bundle replay | 0.25 | 0.48 | 0.75 | 32 KB |

These are measured latency and allocation results. Reciprocal-p50 rates are not reported as measured throughput.

## Lifecycle measurements

At 100,000 events, median lifecycle timings were:

| Shape | Write/seal | Recovery | Index rebuild | Query-service construction |
|---|---:|---:|---:|---:|
| Minimal | 4.21 s | 0.92 s | 1.50 s | 2.2 ms |
| Duplicate | 5.40 s | 0.95 s | 1.93 s | 5.1 ms |
| Full-unique | 6.23 s | 1.01 s | 2.38 s | 3.4 ms |

## GC and bottlenecks

Across 720 applicable phases, 489 recorded non-zero GC deltas, totalling 1,536 collections and 9,834 ms of reported GC time. Pagination produced the largest individual GC deltas.

Measured bottlenecks were:

1. Broad scans such as entity-type, event-type, service-name, and time-range queries, which scan many candidates and materialize returned events.
2. Five-page pagination, which repeats complete query, read, decode, and result-construction work.
3. Duplicate-heavy replay, where the selected bundle contains many events; at 100,000 events it reached approximately 131 ms p50 and 19.45 MB allocation.

These are interpretations of the measured distributions, not production-load projections.

## Memory objective and acceptance boundaries

The prior Stage 5C-D measurements reported approximately 22.25% memory reduction for the 100,000-entry full-unique workload. The original objective was at least 40%; that target remains unmet.

Stage 5C-G did not measure retained heap, dominator sizes, or peak heap. Per-query allocation does not establish retained-heap improvement. Production HTTP throughput and production-load behavior were not measured.

No directly comparable pre-Stage-5C-F end-to-end baseline exists. Therefore this benchmark does not establish an improvement over the previous query implementation. No additional numeric latency acceptance threshold is invented here.

Five repetitions provide useful direction and median estimates, but tail percentiles remain subject to JVM, filesystem-cache, and host variation. Allocation and GC instrumentation can perturb timings.

## Decision and boundaries

Stage 5C-G is **CONDITIONALLY ACCEPTED — CLOSED**.

Accepted:

- Complete benchmark execution and dataset integrity.
- Validation of all 60 processes and 720 applicable phases.
- Current-implementation latency, allocation, GC, and lifecycle measurements.
- Identification of broad-scan, pagination, and duplicate-heavy replay costs.

The benchmark dataset is now the current measured performance reference for DevScope. It is not proof of production readiness and does not prove improvement over the previous implementation.

The 40% full-unique memory objective remains unmet. No subsequent stage is authorized by this closeout. Any optimization or redesign requires separate explicit approval.

## Evidence and provenance

The complete manifest and all original process CSVs, latency samples, logs, and validation support remain unchanged under:

`scratch/bench/stage-5c-g3/`

Primary manifest:

`scratch/bench/stage-5c-g3/full-process-manifest.csv`

This document records the closeout only; it does not move, regenerate, or overwrite benchmark artifacts.

## G3 async handoff and diagnostic projection closeout

This section records the later G3 implementation and focused acceptance verification. It is distinct from the Stage 5C-G benchmark evidence above and does not change the historical benchmark conclusions.

**Decision:** CONDITIONALLY ACCEPTED — G3 IMPLEMENTATION CLOSED

### Implemented behavior

- Spring `TaskDecorator` capture records async submission, execution, and completion lifecycle events.
- Admitted execution and completion events carry an explicit `ASYNC_FOLLOWS_FROM` relationship to the submission event.
- Event-ID emission is admission-aware, so a rejected submission cannot create a false causal link.
- Handoff identifiers are bounded, opaque local identifiers.
- Execution context is propagated and cleared after task completion, including failure paths.
- Transaction scope and transaction resources are not propagated to child execution.
- Capture failures are fail-open and do not replace the application's task outcome.
- The diagnostic projection is deterministic, read-only, and evidence-backed.
- Shared identifiers do not independently establish causality, and the projection makes no unsupported root-cause claims.
- No schema major-version, `.dse` segment-format, queue, or storage redesign was introduced.

### Native JDK 21 verification

- Runtime: Microsoft OpenJDK 21.0.12 (`C:\Users\amank\.jdks\ms-21.0.12`).
- Maven: 3.9.16.
- Command: `mvn -o clean verify`.
- Result: `BUILD SUCCESS`.
- Tests: 79 total; 0 failures; 0 errors; 0 skipped.

### Remaining verification limitations

The following are missing dedicated verification coverage, not observed production defects:

1. Submission without execution.
2. Duplicate or contradictory lifecycle records.
3. The collector admission-failure execution path.
4. Injected capture failures.
5. Full contradictory and missing-evidence diagnostic projection cases.
6. Direct comparison of diagnostic projections before and after storage replay.
7. A legacy on-disk fixture exercising the new projector.
8. Performance measurement remains unavailable: no TaskDecorator overhead, allocation, GC, or queue-drop benchmark exists.
9. No production-readiness claim is established.

Further implementation or additional verification requires a separate explicit product-owner decision. No subsequent stage is authorized by this closeout.
