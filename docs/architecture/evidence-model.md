# Canonical Evidence Model (Stage 1)

**Schema Version:** `1`
**Modules:** `devscope-api` (`io.devscope.api.evidence`), `devscope-core` (`io.devscope.core.*`), `devscope-evidence` (`io.devscope.evidence.*`)
**Status:** Historical Stage 1 contract reference. The canonical model remains the technology-independent contract for the current constrained-hybrid runtime. Storage segments and Spring/JDBC/Kafka integrations are implemented in later modules; OpenTelemetry semantic-convention mapping remains optional interoperability work.

---

## 1. Design Principles

1. **Technology-independent & domain-agnostic:** The model has zero dependencies on Spring Boot, OpenTelemetry SDK, Kafka, Redis, Hibernate, databases, or CLI libraries, and contains no application-specific domain concepts.
2. **Evidence before conclusions:** Repeated operations with distinct `eventId`s are preserved without silent deduplication. Arrival order in an `EvidenceBundle` is preserved verbatim and never treated as proof of execution order.
3. **Never fabricate missing data:** Absent fields remain `Optional.empty()`, `Outcome.UNKNOWN`, `ClockSource.UNKNOWN`, or explicit entries in `missingFields` / `EvidenceCompleteness`.
4. **Default-deny privacy:** Attributes are strictly typed scalars bounded by `EvidenceSchemaLimits` and filtered/tokenized by `RedactionPolicy` (`DefaultRedactionPolicy` + `EvidenceAttributeSanitizer`) before persistence or serialization.

---

## 2. Evidence Envelope (`EvidenceEvent`)

| Group / Field | Type | Requirement | Semantics & Constraints |
|---|---|---|---|
| `schemaVersion` | `String` | **Mandatory** | Canonical schema major version (`"1"`). Unsupported versions are rejected (`UNSUPPORTED_SCHEMA_VERSION`). |
| `eventId` | `String` | **Mandatory** | Unique non-blank identifier without whitespace/control characters (`<= maxIdentifierLength`). Duplicate `eventId`s within an `EvidenceBundle` are rejected (`DUPLICATE_EVENT_ID`). |
| `eventType` | `EventType` | **Mandatory** | Stable semantic category (`HTTP_SERVER`, `HTTP_CLIENT`, `DB_CLIENT`, `SERVICE_OPERATION`, `TRANSACTION_BEGIN`, `TRANSACTION_COMMIT`, `TRANSACTION_ROLLBACK`, `MESSAGE_PUBLISH`, `MESSAGE_CONSUME`, `CACHE_OPERATION`, `DOMAIN_STATE_CHANGE`, `INVARIANT_BOUNDARY`, `INVARIANT_RESULT`, `COLLECTION_GAP`, `EXPORT_FAILURE`, `EVIDENCE_DROPPED`). |
| `timing.observedAt` | `Instant` | **Mandatory** | Wall-clock instant when DevScope observed the event. |
| `timing.clockSource` | `ClockSource` | **Mandatory** | `SYSTEM`, `MONOTONIC_DERIVED`, or `UNKNOWN`. |
| `timing.sourceTimestamp` | `Optional<Instant>` | **Optional** | Original timestamp from source telemetry when available. May differ from `observedAt` due to distributed clock skew. |
| `timing.monotonicTimeNanos` | `Optional<Long>` | **Optional** | Process-local monotonic reading (`>= 0`). Valid only within the originating process instance. |
| `timing.sequenceNumber` | `Optional<Long>` | **Optional** | Non-negative local sequence counter (`>= 0`) when produced by an ordered emitter. |
| `service.name` | `String` | **Mandatory** | Logical service name (`<= maxNameLength`). |
| `service.version` | `Optional<String>` | **Optional** | Application build/version string. |
| `service.instanceId` | `Optional<String>` | **Optional** | Specific process/instance identifier. |
| `service.environment` | `Optional<String>` | **Optional** | Environment label (`local`, `test`, `staging`, `prod`, etc.). |
| `execution.traceId` | `Optional<String>` | **Conditional** | W3C 32-char non-zero lowercase hex trace ID when tracing is active. |
| `execution.spanId` | `Optional<String>` | **Conditional** | W3C 16-char non-zero lowercase hex span ID when span context exists. |
| `execution.parentSpanId` | `Optional<String>` | **Conditional** | W3C 16-char non-zero lowercase hex parent span ID; must not equal `spanId`. |
| `execution.transactionId` | `Optional<String>` | **Conditional** | Application transaction correlation ID when inside/linked to a transaction. |
| `execution.messageId` | `Optional<String>` | **Conditional** | Messaging correlation ID when produced/consumed asynchronously. |
| `execution.correlationId` | `Optional<String>` | **Optional** | Domain/request correlation ID kept strictly separate from `traceId`. |
| `execution.entityType` | `Optional<String>` | **Optional** | Generic entity category label. |
| `execution.entityId` | `Optional<String>` | **Conditional** | Safe or HMAC-tokenized entity identifier (`hmac:...`). |
| `operation.name` | `String` | **Mandatory** | Operation name (`<= maxNameLength`). |
| `operation.kind` | `OperationKind` | **Mandatory** | `SERVER`, `CLIENT`, `PRODUCER`, `CONSUMER`, `INTERNAL`, `UNKNOWN`. |
| `operation.outcome` | `Outcome` | **Mandatory** | `SUCCESS`, `FAILURE`, `UNKNOWN`, or `NOT_APPLICABLE`. |
| `attributes` | `Map<String, AttributeValue>` | **Mandatory (empty allowed)** | Sorted map of typed scalar values (`BOOLEAN`, `INTEGER`, `DECIMAL`, `STRING`, `ENUM`, `TOKENIZED_ID`). Nested objects and unbounded payloads are disallowed. |
| `provenance.origin` | `EvidenceOrigin` | **Mandatory** | How the event was captured (`OPENTELEMETRY_SPAN`, `OPENTELEMETRY_EVENT`, `STARTER_HOOK`, `EXPLICIT_API`, `INVARIANT_HOOK`, `IMPORTED_BUNDLE`, `DERIVED`). |
| `provenance.instrumentationName` | `String` | **Mandatory** | Emitter or adapter identifier. |
| `provenance.instrumentationVersion` | `Optional<String>` | **Optional** | Emitter version when known. |
| `provenance.derivedFromEventIds` | `List<String>` | **Conditional** | Mandatory non-empty list when `origin == DERIVED`; must not reference the event's own `eventId`. |
| `relationships` | `List<EvidenceRelationship>` | **Mandatory (empty allowed)** | Directed links (`PARENT_CHILD`, `CAUSED_BY`, `ASYNC_FOLLOWS_FROM`, `CORRELATED_WITH`, `DERIVED_FROM`) with optional `targetService` and `correlationKey`. |
| `eventCompleteness` | `CompletenessStatus` | **Mandatory** | `COMPLETE`, `PARTIAL`, or `UNKNOWN`. |
| `missingFields` | `Set<String>` | **Mandatory (empty allowed)** | Explicit markers naming missing or redacted fields. |

---

## 3. Timestamp, Ordering, and Correlation Semantics

- **Distributed clock skew:** `sourceTimestamp` may precede or follow `observedAt`. Validation checks non-negativity of `monotonicTimeNanos` and `sequenceNumber`, but intentionally does **not** reject cross-service timestamp skew.
- **Arrival order vs execution order:** `EvidenceBundle.events` preserves the recorded order for deterministic replay and never sorts away arrival order. Causal ordering relies on explicit `parentSpanId`, `PARENT_CHILD`, `CAUSED_BY`, `ASYNC_FOLLOWS_FROM`, and process-local `monotonicTimeNanos` / `sequenceNumber`.
- **Cross-service correlation:** Supported through shared W3C `traceId`, explicit `correlationId` / `transactionId` / `messageId`, and `EvidenceRelationship` with `targetService` and `correlationKey` (`EvidenceBundle.eventsByTraceId`, `eventsByTransactionId`, `eventsByCorrelationId`, `directChildrenOf`, `relatedEvents`).

---

## 4. Validation Rules & Bounds (`EvidenceSchemaLimits`, `EvidenceValidator`)

Default Stage 1 bounds:

- `maxAttributesPerEvent`: `32`
- `maxAttributeKeyLength`: `128`
- `maxAttributeStringLength`: `512`
- `maxSerializedEventBytes`: `8192`
- `maxRelationshipsPerEvent`: `16`
- `maxIdentifierLength`: `128`
- `maxNameLength`: `256`
- `maxMissingFieldMarkers`: `32`
- `maxEventsPerBundle`: `100000`
- `maxBundleBytes`: `16 MiB`

Validation produces structured `ValidationIssue` entries using `ValidationErrorCode`:
`MISSING_MANDATORY_FIELD`, `INVALID_IDENTIFIER`, `INVALID_TIMESTAMP`, `UNSUPPORTED_SCHEMA_VERSION`, `MALFORMED_ATTRIBUTE`, `ATTRIBUTE_LIMIT_EXCEEDED`, `PAYLOAD_LIMIT_EXCEEDED`, `INVALID_RELATIONSHIP`, `DUPLICATE_EVENT_ID`, `MALFORMED_DOCUMENT`.

## 4.1 Runtime admission and provenance

The canonical model is constructed before bounded collector admission. In the current Spring
implementation, `DefaultDevScopeClient` delegates event normalization to the internal
`CanonicalEvidenceAdmission` helper. That helper applies `EvidenceAttributeSanitizer` and the
configured `RedactionPolicy`, performs configured identifier tokenization, assigns event timing,
service identity and provenance, marks missing fields, and delegates to
`AsyncBatchingEvidenceCollector`. It is an internal implementation boundary, not a public source
plugin or generic ingestion API. Existing HTTP, method, transaction, async, JDBC and Spring Kafka
integrations reach it through `DevScopeClient`.

`EvidenceProvenance` distinguishes the capture origin and instrumentation name/version.
`ServiceIdentity` separately identifies the logical service and optional process instance.
`EvidenceRelationship` separately represents directed or associative links. These fields must not
be collapsed into one source identifier, and a trace ID, message ID, timestamp or operation name
does not establish event identity or causality. The current native `DefaultDevScopeClient` path
uses its established shared explicit-API provenance for adapter-emitted events; it does not claim
that JDBC or Kafka labels are independently encoded in the provenance enum.

---

## 5. Serialization (`CanonicalJsonEvidenceCodec`)

- Pure Java 21 deterministic JSON serializer and parser for Stage 1 test fixtures and canonical interchange.
- Uses sorted attribute/set keys and explicit typed attribute wrappers (`{"type":"...","value":...}`) so `INTEGER`, `DECIMAL`, `ENUM`, `STRING`, `BOOLEAN`, and `TOKENIZED_ID` round-trip without type ambiguity.
- Enforces `maxSerializedEventBytes`, `maxBundleBytes`, maximum JSON nesting depth (`16`), and full `EvidenceValidator` checks on both serialize and deserialize.

---

## 6. Known Limitations & Deliberately Deferred Decisions

- **Later implementations:** Storage uses the separate `.dse` segment codec and index documented in the Stage 3 storage reference. Spring, JDBC and Kafka adapters are implemented in later modules and remain optional instrumentation paths. This Stage 1 document does not define those adapters.
- **Optional OpenTelemetry interoperability:** No OpenTelemetry SDK dependency or OTLP mapping is required by the canonical model. Any future mapping must validate into this model and must not replace it.
- **Completeness scope:** `EvidenceCompleteness` is bundle-wide. Its `missingSources` markers can identify known missing source categories, but dropped-event and queue-overflow counters are not natively per-trace, per-transaction or per-adapter. Diagnostic evaluation must treat unscoped loss conservatively.
- **Receipts and lifecycle:** Admission receipts and lifecycle callbacks are runtime integration contracts. `ACCEPTED` is bounded queue admission, `PERSISTED` follows the configured storage write/sync boundary, and `FAILED`/`DROPPED` do not establish persistence. Lifecycle delivery is asynchronous and best effort.
- **No cross-bundle conclusion:** The model supports deterministic replay and explicit relationships within the evidence supplied to an evaluation. It does not by itself provide complete cross-bundle investigation.
- **Schema version `"1"` (resolved):** Canonical schema version `"1"` is the initial canonical evidence schema version across `DevScopeVersion`, `SchemaVersionValidator`, and the engineering manual.
- **Single-process HMAC key handling:** `HmacIdentifierTokenizer` accepts a caller-supplied key (`MIN_KEY_BYTES = 16` floor; `RECOMMENDED_KEY_BYTES = 32` cryptographically random bytes recommended for HMAC-SHA256) and never logs or exposes key material. Key persistence, rotation, and lifecycle remain unresolved and deferred to the local storage/CLI phase.
