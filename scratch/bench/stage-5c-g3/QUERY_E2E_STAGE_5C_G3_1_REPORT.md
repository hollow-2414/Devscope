# Stage 5C-G3.1 — Pilot Output Integrity Correction

## Files changed

- `EvidenceQueryServiceEndToEndBenchG3.java`
- `validate-pilot.ps1`
- `pilot-raw/10000-minimal-rep1.csv`
- `pilot-raw/10000-minimal-rep1-*-latency-ns.csv`
- `query-e2e-stage-5c-g3-pilot-summary.csv`
- This report

All changes are confined to `scratch/bench/stage-5c-g3/`. Historical G/G1 artifacts and all production files remain unchanged.

## Root cause

The process CSV header declared `samples,warmups,checksum`, but `PhaseResult.csvFields()` emitted only `samples,checksum`. Consequently the sample count was parsed as the warmup field and the checksum was shifted/missing. The original checksum also represented only a rolling count-based result, and raw latency files did not persist the per-sample result checksum.

## Corrections

- Serializer now writes the configured sample count, configured warmup count, and rolling checksum in the declared column order.
- Applicable pilot rows now report `samples=32` and `warmups=10`.
- Query checksums now hash the actual returned event IDs. Pagination hashes every page's returned events; replay hashes the replayed event IDs after validating completeness.
- Raw latency files now include `sample,latency_ns,result_checksum` for every measured sample.
- `NOT_APPLICABLE` rows retain explicit status and have empty measurement fields.
- `combined` is applicable only when its required trace/entity dimensions exist; it is therefore `NOT_APPLICABLE` for `minimal`.
- Added a programmatic PowerShell validator for schema types, summary/process agreement, N/A handling, sample counts, warmup counts, non-empty checksums, raw sample counts, and rolling checksum agreement.

## Pilot execution

Exactly the requested pilot was rerun:

- 10,000 events
- `minimal`
- repetition 1
- 10 warmups
- 32 measured samples
- Microsoft OpenJDK 21.0.12
- `-Xms1g -Xmx1g -XX:+UseG1GC`

The real `EvidenceQueryService` executed successfully. Eight applicable cases produced measurements; six optional-dimension cases were explicitly marked `NOT_APPLICABLE`.

## Integrity validation

| Check | Result |
|---|---|
| Applicable rows present | PASS |
| Applicable warmups exactly 10 | PASS |
| Applicable samples exactly 32 | PASS |
| Applicable checksums non-empty | PASS |
| N/A status and empty measurements | PASS |
| CSV numeric/type validation | PASS |
| Summary/process case keys agree | PASS |
| Summary/process status, samples, warmups, checksums agree | PASS |
| Raw latency counts and per-sample checksums agree | PASS |

The validator output was:

```text
applicable_rows_present=PASS
warmups_exactly_10=PASS
samples_exactly_32=PASS
checksums_non_empty=PASS
na_explicit_and_empty=PASS
csv_types_valid=PASS
summary_row_keys_match=PASS
summary_values_match=PASS
raw_latency_counts_and_checksums=PASS
```

## Remaining limitation

This validates only pilot output integrity. It does not execute or statistically validate the 60-process benchmark. Allocation and GC instrumentation can still perturb measured latency, as documented in the G3 methodology.

All required integrity checks pass. **Stage 5C-G3 is accepted; the Stage 5C-G full benchmark (60 processes) is authorized.** No full benchmark was launched in this correction stage.
