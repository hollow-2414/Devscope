# Stage 5C-G Full Benchmark — Execution Status

The approved sequential run was started with the corrected G3 harness, native Microsoft OpenJDK 21.0.12, and `-Xms1g -Xmx1g -XX:+UseG1GC`.

## Completion

- Required processes: 60
- Completed successfully: 23
- Remaining: 37
- Failed: 0 observed
- Full matrix: **incomplete**

The run was stopped after 23 processes because the actual per-process duration was substantially longer than the pilot extrapolation. The next 25k duplicate process was still running after several minutes. No incomplete process was counted as successful, and no aggregate benchmark result is claimed.

Completed combinations:

- 10k minimal: repetitions 1–5
- 10k duplicate: repetitions 1–5
- 10k full-unique: repetitions 1–5
- 25k minimal: repetitions 1–5

## Artifacts

Partial raw process CSVs and per-sample latency files are under `full-raw/`. The orchestration script is `run-full-g3.ps1`; runtime metadata is in `full-runtime.txt`.

The orchestration process was interrupted before its final manifest write, so a manifest was not produced. Existing process CSV filenames provide the 23 completed process identities; the remaining 37 processes have no result files and must be reported as not executed.

## Scope integrity

No production files, tests, POMs, dependencies, storage formats, or runtime configuration were modified. Historical G/G1/G3/G3.1 artifacts were preserved. No Stage 5C-H work was started.

## Limitation

The required 60-process benchmark was not completed, so latency, allocation, GC, lifecycle, cross-shape, and aggregate conclusions cannot be reported. A future authorized continuation should resume the missing combinations with an orchestration manifest written incrementally after every process.
