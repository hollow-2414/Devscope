# Stage 5C-G3 — Bounded Benchmark Harness Pilot

## Scope

Implemented a separate benchmark namespace under `scratch/bench/stage-5c-g3/`. No production source, tests, POMs, dependencies, storage formats, configuration, or query APIs were changed. Historical Stage 5C-G and G1 artifacts were preserved.

The harness measures one `(size, shape, repetition)` per fresh JVM and reuses the prepared service for all query phases. Results are repeated-query measurements against a prepared service with potentially warmed filesystem cache. Query-case order is deterministic.

## Runtime

- Java: Microsoft OpenJDK 21.0.12 (`21.0.12+8-LTS`)
- Javac: 21.0.12
- Maven: Apache Maven 3.9.16, running on Java 21.0.12
- OS: Windows 11 amd64
- JVM: `-Xms1g -Xmx1g -XX:+UseG1GC`

The Maven project build could not be run offline because the local cache lacks the imported Spring Boot dependencies. The benchmark classes were compiled from the existing production sources with the verified JDK 21 and local Jackson artifacts; the pilot executed successfully on JDK 21.

## Harness behavior

- Final defaults: 1,000 measured samples and at least 10 warmups.
- Pilot settings: 32 measured samples and 10 warmups, explicitly passed on the command line.
- Query cases: `firstPage`, event ID, bundle ID, trace ID, transaction ID, correlation ID, entity type, entity ID, event type, service name, time range, combined filters, five-page pagination, and bundle replay.
- `firstPage` preserves the 50-result limit and is not described as a full scan.
- Pagination samples execute five complete service calls.
- Replay samples execute one complete `replayBundle` call.
- Optional dimensions absent from `minimal` are emitted as `NOT_APPLICABLE`.
- Lifecycle timers are separate: write/seal, segment recovery, index rebuild, and query-service construction.
- Latency samples are preserved in per-case `*-latency-ns.csv` files.
- Allocation uses `com.sun.management.ThreadMXBean`; GC counts and time are measured as per-phase deltas.
- Percentiles use nearest rank: `ceil(p × N) - 1` zero-based array index. Deterministic self-checks validate p50, p95, and p99 behavior.

## Pilot execution

Pilot command parameters were equivalent to:

```text
entries=10000 shape=minimal repetition=1 warmups=10 samples=32
```

The pilot exercised selective queries, `firstPage`, five-page pagination, and bundle replay against the real `EvidenceQueryService`. Checksums were consumed and recorded. Eight applicable phases completed; optional-dimension phases were explicitly marked `NOT_APPLICABLE`.

Representative pilot results are in `query-e2e-stage-5c-g3-pilot-summary.csv`; the process CSV and individual latency files are under `pilot-raw/`.

Lifecycle timings for the pilot:

| Phase | Time |
|---|---:|
| Write and seal | 1,205.547 ms |
| Segment recovery | 182.141 ms |
| Index rebuild | 492.931 ms |
| Query-service construction | 19.521 ms |

Allocation tracking was supported. GC counters were supported and reported zero collections/time delta in each pilot phase. This is a valid result, not an assumed zero; the phase deltas were measured directly.

## Runtime estimate

The pilot's eight applicable phases consumed approximately 3.13 seconds for 32 samples. A direct linear extrapolation to 1,000 samples, five repetitions, and all 12 size/shape combinations is approximately 1.63 hours of measured query time. This is only a pilot-based estimate; larger datasets and duplicate/full-unique shapes may be slower.

Including lifecycle work, process startup, filesystem variation, and a conservative 2–3× safety margin gives a planning range of approximately 3.3–5.0 hours. The output volume is expected to be on the order of tens of megabytes: approximately 840,000 latency rows plus process summaries.

This estimate is not a full-matrix measurement and should not be compared as a performance result. It is lower than the prior 5.75-hour extrapolation because the corrected harness reuses the prepared service and the pilot used a minimal 10k workload; the difference is methodological and workload-dependent.

## Acceptance of pilot

The pilot validated:

- Native JDK 21 execution.
- Real segment writing, recovery, index rebuilding, and query-service execution.
- Correct `firstPage` naming and 50-result semantics.
- Five-page cursor progression.
- Bundle replay execution.
- Explicit `NOT_APPLICABLE` handling.
- Percentile self-checks.
- Allocation support and per-phase GC deltas.
- Separate lifecycle timings.
- Per-case checksums and raw latency files.

The final 60-process matrix was **not executed**, as required.

## Remaining limitations

- The pilot used 32 samples and one process, so it does not establish final statistical reliability.
- The full matrix still requires 60 fresh JVMs, 1,000 samples per applicable phase, and five repetitions.
- Filesystem cache warming within a prepared JVM may influence query-case order and results.
- GC and allocation instrumentation can perturb timings.
- Maven reactor verification remains blocked in offline mode by missing cached Spring Boot dependency metadata.
- No pre-Stage-5C-F implementation is available for comparison.

Stage 5C-G3 stops after the pilot. No Stage 5C-H work was started.
