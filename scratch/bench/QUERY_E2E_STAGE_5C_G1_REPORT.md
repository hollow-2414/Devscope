# Stage 5C-G1 — Correct End-to-End Benchmark Measurements

## Status

The corrected benchmark was **not executed** because the mandated statistical matrix is not practically bounded with the existing end-to-end filesystem/JSON workload. The instructions explicitly require stopping instead of reducing samples or hiding incomplete measurements.

## Runtime verification

The required runtime is available and was verified in a temporary process environment:

- `JAVA_HOME=C:\Users\amank\.jdks\ms-21.0.12`
- `java`: OpenJDK 21.0.12, Microsoft, build `21.0.12+8-LTS`
- `javac`: 21.0.12
- Maven: Apache Maven 3.9.16
- Maven runtime: Java 21.0.12, Microsoft, `C:\Users\amank\.jdks\ms-21.0.12`
- OS: Windows 11, amd64

No system-wide environment variables were changed.

## Why execution was stopped

The required matrix contains 12 size/shape combinations, five fresh JVM repetitions, at least 1,000 measured samples per query case, and 14 query cases. That is at least 840,000 complete service calls, including segment-file reads, JSON decoding, pagination, and replay. The historical Stage 5C-G run used only 20 measured samples and already required many minutes for the matrix. Scaling that procedure to the required minimum would take hours and would not provide a bounded, reliable completion within this run.

Therefore no JDK 21 performance measurements, percentiles, GC deltas, allocation results, or lifecycle timings are claimed here.

## Preserved evidence

The original Stage 5C-G harness, report, summary CSV, and raw outputs remain unchanged. They are historical evidence only and are not substituted for this corrected run.

## Files and scope

This report and the status CSV were created under `scratch/bench/` only. No production Java source, tests, POMs, dependencies, storage formats, configuration, or query behavior were modified.

## Remaining gap

A future run needs a bounded benchmark design that still satisfies 1,000 samples and five fresh JVM repetitions—for example, a dedicated benchmark environment with a substantially longer execution budget or a separately approved measurement harness that preserves end-to-end semantics while reducing per-sample setup overhead.

Stage 5C-G1 stops here. No Stage 5C-H work was started.
