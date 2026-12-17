# Stage 3 Architecture: Evidence Storage & Query Engine

> Historical Stage 3 baseline. Storage, recovery, replay, query and catalog capabilities are implemented. The current runtime ownership and canonical admission boundary are described in [ADR-002](../adr/ADR-002-constrained-hybrid-runtime-architecture.md). Proposed-format language below is retained as historical design context.

**Status:** Stage 3 Implemented & Verified Offline (`devscope-storage`)
**Target Module:** `devscope-storage` (depends on `devscope-api`, `devscope-core`, `devscope-evidence`)
**Must Not Depend On:** `devscope-invariants`, Spring Boot, OpenTelemetry SDK, Kafka, Redis, CLI, `devscope-diagnostics`

---

## 1. Storage Format & Framing (`.dse` Segments)

- **Storage layout:** Bounded append-only `.dse` segment files + rebuildable `LocalMetadataIndex` + `quarantine/` directory under a platform-aware base path (`%LOCALAPPDATA%\DevScope` on Windows, `~/.devscope` on Unix).
- **Record frame:** `[Magic 4B][FormatVersion 2B][Flags 2B][PayloadLength 4B][CRC32C 4B][PayloadBytes]`, paired with the pluggable `RecordPayloadCodec`. The current default is `JsonRecordPayloadCodec`, which uses deterministic UTF-8 JSON through `CanonicalJsonEvidenceCodec`; the `.dse` segment contract is implemented and must not be changed by instrumentation adapters.

---

## 2. Crash Safety & Durability Guarantees

- **Write acknowledgment vs durability:** Enqueueing returns queue admission (`ACCEPTED_IN_QUEUE` or `REJECTED_*`), **not** durability. A record is durable only after the writer thread frames, checksums, writes, and applies the configured `SyncMode`:
  - `BATCH_FLUSH` (default): `FileChannel.force(false)` per batch (survives process crash; OS crash/power loss can lose the un-fsynced tail).
  - `FSYNC_PER_BATCH`: `FileChannel.force(true)` per batch (durable against OS crash/power loss at higher write latency).
  - `FSYNC_ON_ROTATION_AND_SHUTDOWN`: `force(true)` only on segment close/rotation and shutdown.
- **Segment rotation & atomic publication:** New segments are initialized as `<id>.dse.tmp`, header written and flushed, and atomically renamed (`ATOMIC_MOVE`) to `<id>.dse`. Closed segments write a footer checkpoint + `force(true)` before rotation.
- **Partial-write recovery:** On startup, `SegmentRecovery` scans segments in order, validates headers and per-record `CRC32C`, stops at the first truncated/corrupt frame, copies the damaged tail/segment into `quarantine/`, truncates or seals the segment at the last valid offset, emits structured `RecoveryWarning`s, and never treats corrupt bytes as valid.

---

## 3. Evidence Loss Observability

`StorageHealthMetrics` tracks four distinct counters (never conflated):
1. `attemptedWrites`
2. `acceptedToQueue`
3. `persistedRecords`
4. `rejectedWrites` (`QUEUE_FULL`, `DISK_FULL`, `IO_ERROR`, `SHUTTING_DOWN`)

- **When storage is unavailable (disk full / I/O error):** Loss is exposed via in-memory `StorageHealthMetrics` and attached to `EvidenceQueryResult.completeness()` / `StorageStatusSnapshot`. **The engine never claims a loss event was persisted to disk unless the disk write actually succeeded.**

### Validation responsibilities

Canonical event construction, privacy processing and bounded collector admission occur before a bundle reaches `LocalEvidenceStore` (through the internal `CanonicalEvidenceAdmission`/collector path). `LocalEvidenceStore` invokes the canonical `EvidenceValidator` as a bundle precondition; this is not a second canonical admission pipeline and it does not normalize source observations or assign provenance. Storage then performs its own persistence-integrity work: frame/header checks, CRC validation, codec decoding, write/sync accounting and recovery/quarantine of truncated or corrupt records. These storage checks establish whether persisted bytes and metadata are valid; they do not replace canonical evidence validation or infer correctness/causality.

---

## 4. Index Consistency & Cursor Pagination

- **Index update ordering:** `LocalMetadataIndex` is updated **only after** the `.dse` frame write succeeds. On startup recovery, any missing, corrupt, or epoch-mismatched index is rebuilt deterministically from valid `.dse` segments.
- **Duplicate `eventId` handling:** Across writes, if an `eventId` already exists in the index, `DuplicateEventPolicy` (`IGNORE_IDEMPOTENT` default, or `REJECT_DUPLICATE`) checks payload equivalence: identical payload is ignored idempotently with a `duplicateIgnoredCount` metric; conflicting payload under the same `eventId` is rejected with a structured `CONFLICTING_EVENT_ID` error.
- **Stable cursor pagination during concurrent writes:** Queries capture a snapshot ceiling `(maxSealedSegmentId, activeSegmentCommittedOffset)` at query start. Cursors encode `(segmentId, byteOffset)` bounded by that ceiling so concurrent appends never shift pages, duplicate, or skip records.

### Bundle identity and replay contract

Bundle IDs are permanent logical keys within an evidence store and **must be unique and
non-reusable for the lifetime of that store**. The default `UuidIdGenerator` makes accidental
reuse highly improbable, but it does not provide a structural uniqueness guarantee. The current
`LocalEvidenceStore.submitBundle()` API accepts caller-supplied bundle IDs and does not enforce
non-reuse.

Reusing a bundle ID is therefore unsupported. `LocalMetadataIndex` can replace the metadata
location associated with that ID while retaining/appending event postings under the same key;
replay may consequently observe a mixed logical bundle rather than a historical incarnation.
Catalog and replay APIs validate the requested ID and persisted record IDs, but they do not carry
or verify a historical-incarnation/version identity. They must not be treated as providing
historical-incarnation guarantees.

Callers must treat every generated or supplied bundle ID as non-reusable after retention, restart,
or recovery. If an application supplies its own ID generator or constructs bundles directly, it is
responsible for preserving this contract.

### Bundle identity safety and relationship resolution

**Accepted decision: Option C — Conservative Abstention.** The current storage implementation
does not structurally guarantee bundle-ID non-reuse and does not provide a verifiable historical
incarnation identity. Consequently, a matching bundle ID is not proof that two observations refer
to the same historical bundle.

This applies to both relationship scopes:

- `SAME_BUNDLE` identifies the intended lookup scope, but replay may contain event postings from
  more than one incarnation when a caller has reused a bundle ID. It must not be advertised as an
  incarnation-safe resolution guarantee.
- `EXPLICIT_BUNDLE` narrows lookup to the declared bundle ID, but the ID alone cannot establish
  that the target is the intended historical incarnation.

New relationship resolution must therefore abstain while incarnation identity is unverified.
Legacy relationships with `UNKNOWN` scope likewise do not establish incarnation-safe resolution.
Existing local relationship helpers retain their historical compatibility behavior for legacy and
same-bundle use; that behavior is not a stronger storage identity guarantee.

Cross-bundle relationship resolution and cross-bundle invariant evaluation remain deferred. No
resolver may infer identity from event IDs, trace IDs, timestamps, service names, message IDs or
correlation keys alone.

A future trusted identity contract would require a `bundleId` together with an immutable
`incarnationId`, persisted and verified during replay so that every included event belongs to the
same incarnation. Introducing that contract would require a separately approved schema/storage
evolution and compatibility treatment for legacy bundles; it is not implemented here.

This identity limitation is separate from completeness. Requested-set coverage, each bundle's
persisted `EvidenceCompleteness`, aggregate evidence completeness, workflow population
completeness, and relationship-resolution completeness remain distinct dimensions. A complete
relationship pass does not prove workflow population completeness, and an identity-abstention
result does not change the underlying bundle completeness values.

---

## 5. Privacy & Symlink-Safe Export/Import

- **Re-redaction on export:** `BundleExportImportService` re-applies `RedactionPolicy` (`EvidenceAttributeSanitizer`) to exported events so stricter export allowlists can be enforced while preserving existing `missingFields` markers.
- **Index & error privacy:** `LocalMetadataIndex` stores `eventId`, `bundleId`, `traceId`, `transactionId` and `correlationId` as the canonical string values supplied by indexed events; the index does not hash or tokenize those identifiers. `entityId` is stored as supplied (and is tokenized only when the upstream capture configuration performed that transformation). Raw event attribute payloads and key material are not indexed. File permissions provide storage access control, not cryptographic protection for these metadata identifiers.
- **Permissions & path safety:** Storage directories and files restrict permissions to the current user (`PosixFilePermissions` on POSIX; `AclFileAttributeView` on Windows where supported). Import/export resolves real paths with `LinkOption.NOFOLLOW_LINKS` and rejects symlinks and path traversal outside the authorized base directory.

---

## 6. Concurrency & Shutdown Lifecycle

- **Read/write coordination:** Closed segments are immutable (`FileChannel.read(buf, pos)` is position-independent). The single writer thread updates `volatile long activeSegmentCommittedOffset` and swaps immutable index snapshots **after** `FileChannel.write` completes, coordinated with a `ReentrantReadWriteLock` on rotation/recovery. Readers never read uncommitted/partial frames.
- **Pinning & retention:** `SegmentPinRegistry` issues `AutoCloseable` `PinLease` handles (`AtomicInteger` ref-count per `segmentId`) for active queries/exports. `RetentionEnforcer` deletes oldest closed segments exceeding `maxTotalBytes` or `maxAge` **only when `pinCount == 0`**.
- **Shutdown ownership and deadline:** `close()` serializes the admission cutoff with submissions, then gives the writer one configured timeout to drain accepted work. On timeout or caller interruption it requests cancellation and interrupts the writer. The writer thread alone accounts for its in-flight batch, drains/accounting queued events, and seals/closes its own `SegmentWriter`; a caller never closes a channel the writer may still use. `close()` waits for that owner-thread cleanup before returning, so the configured timeout bounds the graceful drain opportunity, not necessarily total close latency. A non-interruptible in-flight filesystem operation can therefore extend close beyond the configured timeout. Unpersisted queued/in-flight events are counted as shutdown drops, and records are counted as persisted only after their configured sync operation succeeds.

Storage is a persistence and replay boundary, not the canonical correctness or diagnostic layer.
It validates canonical bundles, writes the existing segment format, rebuilds metadata after recovery,
and reports storage-level warnings. It does not infer causality or convert an indexed record into
a persisted/durable claim before the configured write and sync boundary completes.
