package io.devscope.storage.bundle;

import io.devscope.api.evidence.ClockSource;
import io.devscope.api.evidence.EventType;
import io.devscope.api.evidence.EvidenceOrigin;
import io.devscope.api.evidence.OperationKind;
import io.devscope.api.evidence.Outcome;
import io.devscope.core.time.SystemEvidenceClock;
import io.devscope.evidence.completeness.EvidenceCompleteness;
import io.devscope.evidence.model.EvidenceBundle;
import io.devscope.evidence.model.EvidenceEvent;
import io.devscope.evidence.model.EvidenceProvenance;
import io.devscope.evidence.model.ExecutionContext;
import io.devscope.evidence.model.OperationInfo;
import io.devscope.evidence.model.ServiceIdentity;
import io.devscope.evidence.model.TimestampInfo;
import io.devscope.storage.config.StorageConfig;
import io.devscope.storage.config.SyncMode;
import io.devscope.storage.retention.StorageHealthMetrics;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class StoragePipelineHardeningTest {

    @Test
    void queueCapacityEnforcesEventEquivalentBudgetUnderVariableBundleSizes(@TempDir Path dir) throws Exception {
        SystemEvidenceClock clock = new SystemEvidenceClock();
        StorageConfig config = StorageConfig.builder(dir)
            .maxWriteQueueCapacity(100)
            .maxWriteQueueEvents(6)
            .writeBatchSize(1)
            .build();

        try (LocalEvidenceStore store = LocalEvidenceStore.open(config, clock)) {
            // Simulate disk full? No, fill event budget with 2 bundles of 3 events = 6 events?
            // Writer thread drains async, so submit a large single bundle exceeding budget (8 > 6)
            EvidenceBundle oversized = bundle(4, "b-1", clock.now());
            EvidenceBundle tooBigTotal = bundle(7, "b-too-big", clock.now());
            assertThat(store.submitBundle(tooBigTotal)).isEqualTo(LocalEvidenceStore.EnqueueResult.REJECTED_QUEUE_FULL);
            assertThat(store.submitBundle(oversized)).isEqualTo(LocalEvidenceStore.EnqueueResult.ACCEPTED_IN_QUEUE);
            store.flushAndSync();

            StorageHealthMetrics.Snapshot snap = store.healthMetrics();
            assertThat(snap.attemptedWrites()).isEqualTo(11L);
            assertThat(snap.rejectedQueueFull()).isEqualTo(7L);
            assertThat(snap.acceptedToQueue()).isEqualTo(4L);
            assertThat(snap.persistedRecords()).isEqualTo(4L);
        }
    }

    @Test
    void partialBundleWriteFollowedByIoExceptionDoesNotDoubleCountPersistedOrDuplicateEvents(@TempDir Path dir) throws Exception {
        SystemEvidenceClock clock = new SystemEvidenceClock();
        StorageConfig config = StorageConfig.builder(dir)
            .syncMode(SyncMode.BATCH_FLUSH)
            .build();

        try (LocalEvidenceStore store = LocalEvidenceStore.open(config, clock)) {
            EvidenceBundle first = bundle(3, "b-ok", clock.now());
            assertThat(store.submitBundle(first)).isEqualTo(LocalEvidenceStore.EnqueueResult.ACCEPTED_IN_QUEUE);
            store.flushAndSync();

            // Fail after writing 2 new events of a 5-event bundle (where 1 event is a duplicate of first)
            EvidenceEvent dupEvent = first.events().get(0);
            EvidenceBundle second = new EvidenceBundle(
                "1",
                "b-ok",
                clock.now(),
                List.of(
                    dupEvent,
                    event("ev-p-1", clock.now()),
                    event("ev-p-2", clock.now()),
                    event("ev-p-3", clock.now()),
                    event("ev-p-4", clock.now())
                ),
                EvidenceCompleteness.builder()
                    .stateSnapshotComplete(true)
                    .transactionBoundaryKnown(true)
                    .correlationKnown(true)
                    .build()
            );

            store.setSimulateWriteFailureAfterRecords(2);
            assertThat(store.submitBundle(second)).isEqualTo(LocalEvidenceStore.EnqueueResult.ACCEPTED_IN_QUEUE);
            store.flushAndSync();

            StorageHealthMetrics.Snapshot snap = store.healthMetrics();
            assertThat(snap.persistedRecords()).isEqualTo(3L);
            assertThat(snap.duplicateIgnored()).isEqualTo(1L);
            assertThat(snap.rejectedIoError()).isEqualTo(4L);
            assertThat(snap.persistedRecords() + snap.duplicateIgnored() + snap.rejectedIoError())
                .isEqualTo(snap.acceptedToQueue());
        }
    }

    @Test
    void syncFailureAfterSuccessfulRecordWritesDoesNotReportFalsePersistenceSuccess(@TempDir Path dir) throws Exception {
        SystemEvidenceClock clock = new SystemEvidenceClock();
        StorageConfig config = StorageConfig.builder(dir)
            .syncMode(SyncMode.FSYNC_PER_BATCH)
            .build();

        try (LocalEvidenceStore store = LocalEvidenceStore.open(config, clock)) {
            store.setSimulateSyncFailure(true);
            EvidenceBundle bundle = bundle(4, "b-sync-fail", clock.now());
            assertThat(store.submitBundle(bundle)).isEqualTo(LocalEvidenceStore.EnqueueResult.ACCEPTED_IN_QUEUE);
            store.flushAndSync();

            StorageHealthMetrics.Snapshot snap = store.healthMetrics();
            assertThat(snap.attemptedWrites()).isEqualTo(4L);
            assertThat(snap.acceptedToQueue()).isEqualTo(4L);
            assertThat(snap.persistedRecords()).isZero();
            assertThat(snap.rejectedIoError()).isEqualTo(4L);
        }
    }

    @Test
    void shutdownRejectsNewSubmissionsWithShutdownStatus(@TempDir Path dir) throws Exception {
        SystemEvidenceClock clock = new SystemEvidenceClock();
        LocalEvidenceStore store = LocalEvidenceStore.open(StorageConfig.builder(dir).build(), clock);
        store.close();

        EvidenceBundle bundle = bundle(2, "b-after-close", clock.now());
        assertThat(store.submitBundle(bundle)).isEqualTo(LocalEvidenceStore.EnqueueResult.REJECTED_SHUTTING_DOWN);

        StorageHealthMetrics.Snapshot snap = store.healthMetrics();
        assertThat(snap.rejectedShuttingDown()).isEqualTo(2L);
        assertThat(snap.persistedRecords()).isZero();
    }

    private static EvidenceBundle bundle(int count, String bundleId, Instant now) {
        List<EvidenceEvent> events = java.util.stream.IntStream.range(0, count)
            .mapToObj(i -> event(bundleId + "-ev-" + i + "-" + UUID.randomUUID(), now))
            .toList();
        return new EvidenceBundle(
            "1",
            bundleId,
            now,
            events,
            EvidenceCompleteness.builder()
                .stateSnapshotComplete(true)
                .transactionBoundaryKnown(true)
                .correlationKnown(true)
                .build()
        );
    }

    private static EvidenceEvent event(String eventId, Instant now) {
        return EvidenceEvent.builder()
            .eventId(eventId)
            .eventType(EventType.SERVICE_OPERATION)
            .timing(new TimestampInfo(now, ClockSource.SYSTEM, Optional.empty(), Optional.of(1L), Optional.of(1L)))
            .service(new ServiceIdentity("svc", Optional.empty(), Optional.empty(), Optional.empty()))
            .execution(ExecutionContext.builder().build())
            .operation(new OperationInfo("op", OperationKind.INTERNAL, Outcome.SUCCESS))
            .provenance(EvidenceProvenance.direct(EvidenceOrigin.EXPLICIT_API, "test", "1"))
            .build();
    }
}
