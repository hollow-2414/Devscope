package io.devscope.storage.bundle;

import io.devscope.api.evidence.ClockSource;
import io.devscope.api.evidence.EventType;
import io.devscope.api.evidence.EvidenceOrigin;
import io.devscope.api.evidence.OperationKind;
import io.devscope.api.evidence.Outcome;
import io.devscope.core.time.FixedEvidenceClock;
import io.devscope.evidence.completeness.EvidenceCompleteness;
import io.devscope.evidence.model.EvidenceBundle;
import io.devscope.evidence.model.EvidenceEvent;
import io.devscope.evidence.model.EvidenceProvenance;
import io.devscope.evidence.model.OperationInfo;
import io.devscope.evidence.model.ServiceIdentity;
import io.devscope.evidence.model.TimestampInfo;
import io.devscope.storage.config.StorageConfig;
import io.devscope.storage.config.SyncMode;
import io.devscope.storage.query.EvidenceQuery;
import io.devscope.storage.query.EvidenceQueryResult;
import io.devscope.storage.retention.StorageHealthMetrics;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class LocalEvidenceStoreConcurrencyTest {

    @TempDir
    Path tempDir;

    @Test
    void persistsRotatesReplaysAcrossRestartAndMaintainsStableCursorDuringConcurrentWrites() throws Exception {
        Instant now = Instant.parse("2026-12-09T10:00:00Z");
        FixedEvidenceClock clock = new FixedEvidenceClock(now);
        StorageConfig config = StorageConfig.builder(tempDir)
            .maxSegmentSizeBytes(700L) // Force frequent segment rotation
            .maxTotalBytes(1024L * 1024L)
            .syncMode(SyncMode.BATCH_FLUSH)
            .build();

        try (LocalEvidenceStore store = LocalEvidenceStore.open(config, clock)) {
            for (int i = 0; i < 6; i++) {
                EvidenceBundle b = singleEventBundle("b-" + i, "evt-" + i, now.plusMillis(i));
                assertThat(store.submitBundle(b)).isEqualTo(LocalEvidenceStore.EnqueueResult.ACCEPTED_IN_QUEUE);
            }
            store.flushAndSync();

            // Start paginated query at page size 2
            EvidenceQueryResult page1 = store.query(EvidenceQuery.builder().limit(2).build());
            assertThat(page1.events()).hasSize(2);
            assertThat(page1.nextCursor()).isPresent();

            // Concurrently append more bundles while paginating
            for (int i = 6; i < 10; i++) {
                store.submitBundle(singleEventBundle("b-" + i, "evt-" + i, now.plusMillis(i)));
            }
            store.flushAndSync();

            // Continue pagination using page1's cursor -> must stay bounded by page1's snapshot ceiling (6 events total)
            List<String> paginatedIds = new ArrayList<>(page1.events().stream().map(EvidenceEvent::eventId).toList());
            OptionalCursorLoop:
            {
                var cursor = page1.nextCursor();
                while (cursor.isPresent()) {
                    EvidenceQueryResult next = store.query(EvidenceQuery.builder().limit(2).cursor(cursor.get()).build());
                    next.events().forEach(e -> paginatedIds.add(e.eventId()));
                    cursor = next.nextCursor();
                }
            }
            assertThat(paginatedIds).containsExactly("evt-0", "evt-1", "evt-2", "evt-3", "evt-4", "evt-5");
        }

        // Re-open store on same directory -> must recover and replay all 10 bundles
        try (LocalEvidenceStore reopened = LocalEvidenceStore.open(config, clock)) {
            assertThat(reopened.recoveryWarnings()).isEmpty();
            assertThat(reopened.replayBundle("b-9")).isPresent();
            assertThat(reopened.query(EvidenceQuery.builder().limit(50).build()).events()).hasSize(10);
        }
    }

    @Test
    void tracksQueueOverflowDiskFullAndBoundedShutdownWithoutCrashing() throws Exception {
        Instant now = Instant.parse("2026-12-09T10:00:00Z");
        FixedEvidenceClock clock = new FixedEvidenceClock(now);
        StorageConfig tightConfig = StorageConfig.builder(tempDir)
            .maxWriteQueueCapacity(1)
            .writeBatchSize(1)
            .shutdownFlushTimeout(Duration.ofMillis(200))
            .build();

        LocalEvidenceStore store = LocalEvidenceStore.open(tightConfig, clock);
        store.setSimulateDiskFull(true);

        // First bundle enters queue; burst of 20 forces queue overflow and/or disk-full rejection
        int rejectedQueue = 0;
        for (int i = 0; i < 20; i++) {
            LocalEvidenceStore.EnqueueResult res = store.submitBundle(
                singleEventBundle("bf-" + i, "ef-" + i, now.plusMillis(i))
            );
            if (res == LocalEvidenceStore.EnqueueResult.REJECTED_QUEUE_FULL) {
                rejectedQueue++;
            }
        }
        store.flushAndSync();

        StorageHealthMetrics.Snapshot snap = store.healthMetrics();
        assertThat(snap.attemptedWrites()).isEqualTo(20L);
        assertThat(snap.persistedRecords()).isZero();
        assertThat(snap.totalRejectedWrites()).isEqualTo(20L);
        assertThat(snap.rejectedQueueFull()).isEqualTo(rejectedQueue);

        // Completeness surfaced via query reflects unpersisted losses
        EvidenceQueryResult queryRes = store.query(EvidenceQuery.builder().limit(10).build());
        assertThat(queryRes.completeness().droppedEventCount()).isEqualTo(20L);
        assertThat(queryRes.completeness().stateSnapshotComplete()).isFalse();

        store.close();
        assertThat(store.submitBundle(singleEventBundle("after", "ea", now)))
            .isEqualTo(LocalEvidenceStore.EnqueueResult.REJECTED_SHUTTING_DOWN);
    }

    @Test
    void shutdownWhileWriterIsIdleSealsOnceAndLeavesNoPendingEvents() throws Exception {
        LocalEvidenceStore store = LocalEvidenceStore.open(StorageConfig.builder(tempDir).build(),
            new FixedEvidenceClock(Instant.parse("2026-12-09T10:00:00Z")));

        store.close();
        store.close();

        assertThat(store.queuedEventCount()).isZero();
        assertThat(store.inFlightEventCount()).isZero();
        assertThat(store.healthMetrics().droppedOnShutdown()).isZero();
    }

    @Test
    void fsyncOnShutdownDoesNotReportPersistenceBeforeSegmentForceSucceeds() throws Exception {
        Instant now = Instant.parse("2026-12-09T10:00:00Z");
        StorageConfig config = StorageConfig.builder(tempDir)
            .syncMode(SyncMode.FSYNC_ON_ROTATION_AND_SHUTDOWN)
            .build();
        LocalEvidenceStore store = LocalEvidenceStore.open(config, new FixedEvidenceClock(now));
        assertThat(store.submitBundle(singleEventBundle("fsync-at-close", "event", now)))
            .isEqualTo(LocalEvidenceStore.EnqueueResult.ACCEPTED_IN_QUEUE);

        store.flushAndSync();
        assertThat(store.inFlightEventCount()).isZero();
        assertThat(store.healthMetrics().persistedRecords()).isZero();

        store.close();
        assertThat(store.healthMetrics().persistedRecords()).isEqualTo(1L);
    }

    @Test
    void shutdownWaitsForActiveBatchAndPersistsBeforeWriterSeals() throws Exception {
        Instant now = Instant.parse("2026-12-09T10:00:00Z");
        StorageConfig config = StorageConfig.builder(tempDir)
            .shutdownFlushTimeout(Duration.ofSeconds(5))
            .build();
        LocalEvidenceStore store = LocalEvidenceStore.open(config, new FixedEvidenceClock(now));
        CountDownLatch persistStarted = new CountDownLatch(1);
        CountDownLatch releasePersist = new CountDownLatch(1);
        store.setBeforeBundleWriteHook(() -> {
            persistStarted.countDown();
            awaitUninterruptibly(releasePersist);
        });
        assertThat(store.submitBundle(singleEventBundle("active", "active-event", now)))
            .isEqualTo(LocalEvidenceStore.EnqueueResult.ACCEPTED_IN_QUEUE);
        assertThat(persistStarted.await(5, TimeUnit.SECONDS)).isTrue();

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            CountDownLatch closeEntered = new CountDownLatch(1);
            Future<?> closing = executor.submit(() -> {
                closeEntered.countDown();
                store.close();
                return null;
            });
            assertThat(closeEntered.await(5, TimeUnit.SECONDS)).isTrue();
            releasePersist.countDown();
            closing.get(5, TimeUnit.SECONDS);
        } finally {
            releasePersist.countDown();
            executor.shutdownNow();
        }

        assertThat(store.healthMetrics().persistedRecords()).isEqualTo(1L);
        assertThat(store.healthMetrics().droppedOnShutdown()).isZero();
        assertThat(store.inFlightEventCount()).isZero();
    }

    @Test
    void deadlineCancellationAccountsForInFlightAndQueuedEventsBeforeSealing() throws Exception {
        Instant now = Instant.parse("2026-12-09T10:00:00Z");
        StorageConfig config = StorageConfig.builder(tempDir)
            .maxWriteQueueCapacity(1)
            .writeBatchSize(1)
            .shutdownFlushTimeout(Duration.ofMillis(1))
            .build();
        LocalEvidenceStore store = LocalEvidenceStore.open(config, new FixedEvidenceClock(now));
        CountDownLatch persistStarted = new CountDownLatch(1);
        CountDownLatch workerInterrupted = new CountDownLatch(1);
        CountDownLatch releasePersist = new CountDownLatch(1);
        store.setBeforeBundleWriteHook(() -> {
            persistStarted.countDown();
            while (true) {
                try {
                    releasePersist.await();
                    return;
                } catch (InterruptedException ex) {
                    workerInterrupted.countDown();
                    // Hold the in-flight operation so the test can verify that close never
                    // seals the segment from the caller thread.
                }
            }
        });

        assertThat(store.submitBundle(singleEventBundle("in-flight", "in-flight-event", now)))
            .isEqualTo(LocalEvidenceStore.EnqueueResult.ACCEPTED_IN_QUEUE);
        assertThat(persistStarted.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(store.submitBundle(singleEventBundle("queued", "queued-event", now)))
            .isEqualTo(LocalEvidenceStore.EnqueueResult.ACCEPTED_IN_QUEUE);
        assertThat(store.submitBundle(singleEventBundle("overflow", "overflow-event", now)))
            .isEqualTo(LocalEvidenceStore.EnqueueResult.REJECTED_QUEUE_FULL);

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<?> closing = executor.submit(() -> {
                store.close();
                return null;
            });
            assertThat(workerInterrupted.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(closing.isDone()).isFalse();
            assertThat(store.inFlightEventCount()).isEqualTo(1L);
            assertThat(store.queuedEventCount()).isEqualTo(1L);
            assertThat(store.healthMetrics().persistedRecords()).isZero();

            releasePersist.countDown();
            closing.get(5, TimeUnit.SECONDS);
        } finally {
            releasePersist.countDown();
            executor.shutdownNow();
        }

        StorageHealthMetrics.Snapshot snapshot = store.healthMetrics();
        assertThat(snapshot.attemptedWrites()).isEqualTo(3L);
        assertThat(snapshot.acceptedToQueue()).isEqualTo(2L);
        assertThat(snapshot.rejectedQueueFull()).isEqualTo(1L);
        assertThat(snapshot.droppedOnShutdown()).isEqualTo(2L);
        assertThat(snapshot.persistedRecords()).isZero();
        assertThat(store.queuedEventCount()).isZero();
        assertThat(store.inFlightEventCount()).isZero();

        // Re-opening is safe only after the old writer has exited and sealed its own segment.
        try (LocalEvidenceStore reopened = LocalEvidenceStore.open(config, new FixedEvidenceClock(now))) {
            assertThat(reopened.query(EvidenceQuery.builder().limit(10).build()).events()).isEmpty();
        }
    }

    @Test
    void concurrentCloseCallsShareOneWriterTermination() throws Exception {
        Instant now = Instant.parse("2026-12-09T10:00:00Z");
        LocalEvidenceStore store = LocalEvidenceStore.open(StorageConfig.builder(tempDir).build(),
            new FixedEvidenceClock(now));
        CountDownLatch persistStarted = new CountDownLatch(1);
        CountDownLatch releasePersist = new CountDownLatch(1);
        store.setBeforeBundleWriteHook(() -> {
            persistStarted.countDown();
            awaitUninterruptibly(releasePersist);
        });
        store.submitBundle(singleEventBundle("concurrent-close", "event", now));
        assertThat(persistStarted.await(5, TimeUnit.SECONDS)).isTrue();

        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch callersReady = new CountDownLatch(2);
            Future<?> first = executor.submit(() -> { callersReady.countDown(); store.close(); return null; });
            Future<?> second = executor.submit(() -> { callersReady.countDown(); store.close(); return null; });
            assertThat(callersReady.await(5, TimeUnit.SECONDS)).isTrue();
            releasePersist.countDown();
            first.get(5, TimeUnit.SECONDS);
            second.get(5, TimeUnit.SECONDS);
        } finally {
            releasePersist.countDown();
            executor.shutdownNow();
        }
        assertThat(store.healthMetrics().persistedRecords()).isEqualTo(1L);
        assertThat(store.healthMetrics().droppedOnShutdown()).isZero();
    }

    @Test
    void interruptedCloseCancelsDrainAndRestoresCallersInterruptStatus() throws Exception {
        Instant now = Instant.parse("2026-12-09T10:00:00Z");
        LocalEvidenceStore store = LocalEvidenceStore.open(StorageConfig.builder(tempDir).build(),
            new FixedEvidenceClock(now));
        CountDownLatch persistStarted = new CountDownLatch(1);
        CountDownLatch workerInterrupted = new CountDownLatch(1);
        CountDownLatch releasePersist = new CountDownLatch(1);
        store.setBeforeBundleWriteHook(() -> {
            persistStarted.countDown();
            try {
                releasePersist.await();
            } catch (InterruptedException ex) {
                workerInterrupted.countDown();
            }
        });
        store.submitBundle(singleEventBundle("interrupted", "event", now));
        assertThat(persistStarted.await(5, TimeUnit.SECONDS)).isTrue();

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<Boolean> interruptedOnReturn = executor.submit(() -> {
                Thread.currentThread().interrupt();
                store.close();
                return Thread.currentThread().isInterrupted();
            });
            assertThat(workerInterrupted.await(5, TimeUnit.SECONDS)).isTrue();
            releasePersist.countDown();
            assertThat(interruptedOnReturn.get(5, TimeUnit.SECONDS)).isTrue();
        } finally {
            releasePersist.countDown();
            executor.shutdownNow();
        }
        assertThat(store.inFlightEventCount()).isZero();
    }

    private static void awaitUninterruptibly(CountDownLatch latch) {
        boolean interrupted = false;
        while (true) {
            try {
                latch.await();
                break;
            } catch (InterruptedException ex) {
                interrupted = true;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private static EvidenceBundle singleEventBundle(String bundleId, String eventId, Instant ts) {
        EvidenceEvent event = EvidenceEvent.builder()
            .eventId(eventId)
            .eventType(EventType.SERVICE_OPERATION)
            .timing(TimestampInfo.of(ts, ClockSource.SYSTEM))
            .service(ServiceIdentity.of("svc"))
            .operation(new OperationInfo("op", OperationKind.INTERNAL, Outcome.SUCCESS))
            .provenance(EvidenceProvenance.direct(EvidenceOrigin.EXPLICIT_API, "test", "0.1"))
            .build();
        return new EvidenceBundle("1", bundleId, ts, List.of(event), EvidenceCompleteness.builder().build());
    }
}
