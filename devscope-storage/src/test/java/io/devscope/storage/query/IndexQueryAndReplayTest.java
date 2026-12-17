package io.devscope.storage.query;

import io.devscope.api.evidence.ClockSource;
import io.devscope.api.evidence.EventType;
import io.devscope.api.evidence.EvidenceOrigin;
import io.devscope.api.evidence.OperationKind;
import io.devscope.api.evidence.Outcome;
import io.devscope.api.invariant.ConsistencyModel;
import io.devscope.api.invariant.EnvironmentScope;
import io.devscope.api.invariant.EvaluationStatus;
import io.devscope.api.invariant.InvariantMetadata;
import io.devscope.api.invariant.Severity;
import io.devscope.core.time.FixedEvidenceClock;
import io.devscope.evidence.completeness.EvidenceCompleteness;
import io.devscope.evidence.model.AttributeValue;
import io.devscope.evidence.model.EvidenceBundle;
import io.devscope.evidence.model.EvidenceEvent;
import io.devscope.evidence.model.EvidenceProvenance;
import io.devscope.evidence.model.ExecutionContext;
import io.devscope.evidence.model.OperationInfo;
import io.devscope.evidence.model.ServiceIdentity;
import io.devscope.evidence.model.TimestampInfo;
import io.devscope.invariants.engine.DefaultInvariantRegistry;
import io.devscope.invariants.engine.EngineEvaluationSummary;
import io.devscope.invariants.engine.EvaluationEngineConfig;
import io.devscope.invariants.engine.InvariantEngine;
import io.devscope.invariants.families.StateTransitionInvariant;
import io.devscope.storage.config.DuplicateEventPolicy;
import io.devscope.storage.config.PlatformStoragePathProvider;
import io.devscope.storage.config.SyncMode;
import io.devscope.storage.index.EventIndexEntry;
import io.devscope.storage.index.LocalMetadataIndex;
import io.devscope.storage.retention.SegmentPinRegistry;
import io.devscope.storage.retention.StorageHealthMetrics;
import io.devscope.storage.segment.JsonRecordPayloadCodec;
import io.devscope.storage.segment.SegmentFormat;
import io.devscope.storage.segment.SegmentRecovery;
import io.devscope.storage.segment.SegmentWriter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class IndexQueryAndReplayTest {

    @TempDir
    Path tempDir;

    @Test
    void rebuildsIndexQueriesByAllKeysPaginatesAndReplaysIntoStage2Engine() throws IOException {
        PlatformStoragePathProvider paths = new PlatformStoragePathProvider(tempDir);
        paths.ensureDirectories();
        JsonRecordPayloadCodec codec = new JsonRecordPayloadCodec();

        Instant t0 = Instant.parse("2026-12-09T10:00:00Z");
        String traceId = "0123456789abcdef0123456789abcdef";

        EvidenceEvent e1 = stateEvent("evt-1", "wf", "ent-1", "INIT", "ACTIVE", traceId, "tx-1", "corr-1", t0);
        EvidenceEvent e2 = stateEvent("evt-2", "wf", "ent-1", "ACTIVE", "INVALID_END", traceId, "tx-2", "corr-2", t0.plusSeconds(1));
        EvidenceBundle originalBundle = new EvidenceBundle(
            "1", "bundle-replay-1", t0, List.of(e1, e2), EvidenceCompleteness.builder().build()
        );

        try (SegmentWriter writer = SegmentWriter.createNew(paths.segmentsDir(), 1L, t0.toEpochMilli(), 64 * 1024)) {
            writer.appendRecord(SegmentFormat.RECORD_TYPE_BUNDLE_META, codec.encodeBundleMeta(originalBundle), t0.toEpochMilli());
            writer.appendRecord(SegmentFormat.RECORD_TYPE_EVENT, codec.encodeEvent(originalBundle.bundleId(), e1), t0.toEpochMilli());
            writer.appendRecord(SegmentFormat.RECORD_TYPE_EVENT, codec.encodeEvent(originalBundle.bundleId(), e2), t0.plusSeconds(1).toEpochMilli());
            writer.sync(SyncMode.FSYNC_PER_BATCH);
        }

        SegmentRecovery.RecoveryResult recovered = new SegmentRecovery(64 * 1024).recover(paths);
        LocalMetadataIndex index = new LocalMetadataIndex();
        index.rebuildFromRecoveredSegments(recovered.segments(), codec);

        // Verify duplicate & conflicting eventId detection
        byte[] e1Bytes = codec.encodeEvent(originalBundle.bundleId(), e1);
        assertThat(index.checkDuplicate("evt-1", SegmentFormat.crc32c(e1Bytes), DuplicateEventPolicy.IGNORE_IDEMPOTENT))
            .isEqualTo(LocalMetadataIndex.DuplicateCheckResult.DUPLICATE_IGNORED);
        assertThat(index.checkDuplicate("evt-1", 12345, DuplicateEventPolicy.IGNORE_IDEMPOTENT))
            .isEqualTo(LocalMetadataIndex.DuplicateCheckResult.CONFLICTING_PAYLOAD);

        EvidenceQueryService queryService = new EvidenceQueryService(
            paths, index, codec, new SegmentPinRegistry(), new StorageHealthMetrics(),
            recovered.warnings(), 64 * 1024, 100
        );

        // Lookup by eventId, traceId, transactionId, correlationId, entityId, and time range
        assertThat(queryService.query(EvidenceQuery.builder().eventId("evt-1").build()).events()).containsExactly(e1);
        assertThat(queryService.query(EvidenceQuery.builder().bundleId("bundle-replay-1").build()).events()).containsExactly(e1, e2);
        assertThat(queryService.query(EvidenceQuery.builder().traceId(traceId).build()).events()).containsExactly(e1, e2);
        assertThat(queryService.query(EvidenceQuery.builder().transactionId("tx-2").build()).events()).containsExactly(e2);
        assertThat(queryService.query(EvidenceQuery.builder().correlationId("corr-1").build()).events()).containsExactly(e1);
        assertThat(queryService.query(EvidenceQuery.builder().entityType("wf").build()).events()).containsExactly(e1, e2);
        assertThat(queryService.query(EvidenceQuery.builder().entityId("ent-1").build()).events()).containsExactly(e1, e2);
        assertThat(queryService.query(EvidenceQuery.builder().eventType(EventType.DOMAIN_STATE_CHANGE).build()).events()).containsExactly(e1, e2);
        assertThat(queryService.query(EvidenceQuery.builder().serviceName("svc").build()).events()).containsExactly(e1, e2);
        assertThat(queryService.query(EvidenceQuery.builder()
            .fromObservedAt(t0.plusMillis(500)).toObservedAt(t0.plusSeconds(2)).build()).events()).containsExactly(e2);

        // Cursor pagination (page size 1)
        EvidenceQueryResult page1 = queryService.query(EvidenceQuery.builder().limit(1).build());
        assertThat(page1.events()).containsExactly(e1);
        assertThat(page1.truncatedByLimit()).isTrue();
        assertThat(page1.nextCursor()).isPresent();

        EvidenceQueryResult page2 = queryService.query(EvidenceQuery.builder().limit(1).cursor(page1.nextCursor().get()).build());
        assertThat(page2.events()).containsExactly(e2);
        assertThat(page2.truncatedByLimit()).isFalse();

        // Deterministic replay into Stage 2 InvariantEngine
        EvidenceBundle replayed = queryService.replayBundle("bundle-replay-1").orElseThrow();
        assertThat(replayed).isEqualTo(originalBundle);

        InvariantMetadata meta = new InvariantMetadata(
            "qa", Severity.ERROR, Set.of(EnvironmentScope.TEST), ConsistencyModel.IMMEDIATE, Optional.empty()
        );
        StateTransitionInvariant rule = StateTransitionInvariant.builder()
            .id("wf.state")
            .version("1.0.0")
            .description("Allowed transitions")
            .metadata(meta)
            .entityType("wf")
            .allowedTransitions(Set.of(new StateTransitionInvariant.TransitionPair("INIT", "ACTIVE")))
            .build();
        DefaultInvariantRegistry registry = new DefaultInvariantRegistry();
        registry.register(rule);

        AtomicInteger seq1 = new AtomicInteger(1);
        AtomicInteger seq2 = new AtomicInteger(1);
        EngineEvaluationSummary directSummary = new InvariantEngine(
            EvaluationEngineConfig.defaults(), new FixedEvidenceClock(t0), () -> "e-" + seq1.getAndIncrement()
        ).evaluate(originalBundle, registry, EnvironmentScope.TEST);

        EngineEvaluationSummary replayedSummary = new InvariantEngine(
            EvaluationEngineConfig.defaults(), new FixedEvidenceClock(t0), () -> "e-" + seq2.getAndIncrement()
        ).evaluate(replayed, registry, EnvironmentScope.TEST);

        assertThat(replayedSummary).isEqualTo(directSummary);
        assertThat(replayedSummary.aggregateStatus()).isEqualTo(EvaluationStatus.VIOLATED);
    }

    private static EvidenceEvent stateEvent(
        String id, String entityType, String entityId, String from, String to,
        String traceId, String txId, String corrId, Instant ts
    ) {
        return EvidenceEvent.builder()
            .eventId(id)
            .eventType(EventType.DOMAIN_STATE_CHANGE)
            .timing(TimestampInfo.of(ts, ClockSource.SYSTEM))
            .service(ServiceIdentity.of("svc"))
            .execution(ExecutionContext.builder()
                .traceId(traceId)
                .transactionId(txId)
                .correlationId(corrId)
                .entityType(entityType)
                .entityId(entityId)
                .build())
            .operation(new OperationInfo("mutate", OperationKind.INTERNAL, Outcome.SUCCESS))
            .attribute("previousState", AttributeValue.ofEnum(from))
            .attribute("newState", AttributeValue.ofEnum(to))
            .provenance(EvidenceProvenance.direct(EvidenceOrigin.EXPLICIT_API, "test", "0.1"))
            .build();
    }
}
