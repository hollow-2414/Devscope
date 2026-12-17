package io.devscope.spring.boot.autoconfigure;

import io.devscope.api.evidence.ClockSource;
import io.devscope.api.capture.BundleLifecycleEvent;
import io.devscope.api.capture.BundleAdmissionReceipt;
import io.devscope.api.evidence.EventType;
import io.devscope.api.evidence.EvidenceOrigin;
import io.devscope.api.evidence.OperationKind;
import io.devscope.api.evidence.Outcome;
import io.devscope.core.id.IdGenerator;
import io.devscope.core.id.UuidIdGenerator;
import io.devscope.core.time.SystemEvidenceClock;
import io.devscope.evidence.model.EvidenceBundle;
import io.devscope.evidence.model.EvidenceEvent;
import io.devscope.evidence.model.EvidenceProvenance;
import io.devscope.evidence.model.ExecutionContext;
import io.devscope.evidence.model.OperationInfo;
import io.devscope.evidence.model.ServiceIdentity;
import io.devscope.evidence.model.TimestampInfo;
import io.devscope.spring.boot.autoconfigure.capture.AsyncBatchingEvidenceCollector;
import io.devscope.spring.boot.autoconfigure.capture.CollectorHealthMetrics;
import io.devscope.storage.bundle.LocalEvidenceStore;
import io.devscope.storage.config.StorageConfig;
import io.devscope.storage.query.EvidenceQuery;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;

class CollectorPipelineHardeningTest {

    @Test
    void admissionReceiptExposesBundleIdWithoutClaimingPersistence(@TempDir Path dir) throws Exception {
        SystemEvidenceClock clock = new SystemEvidenceClock();
        try (LocalEvidenceStore store = LocalEvidenceStore.open(StorageConfig.builder(dir).build(), clock)) {
            AsyncBatchingEvidenceCollector collector = new AsyncBatchingEvidenceCollector(
                16, 1, Duration.ofMillis(10), Duration.ofSeconds(2), store, clock,
                new UuidIdGenerator(), new CollectorHealthMetrics());
            CountDownLatch writeStarted = new CountDownLatch(1);
            CountDownLatch releaseWrite = new CountDownLatch(1);
            store.setBeforeBundleWriteHook(() -> {
                writeStarted.countDown();
                try { releaseWrite.await(5, TimeUnit.SECONDS); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            });
            collector.start();
            try {
                CompletionStage<BundleAdmissionReceipt> stage =
                    collector.submitWithReceipt(event("receipt-event", clock.now()));
                assertThat(writeStarted.await(5, TimeUnit.SECONDS)).isTrue();
                BundleAdmissionReceipt receipt = stage.toCompletableFuture().get(5, TimeUnit.SECONDS);
                assertThat(receipt.status()).isEqualTo(BundleAdmissionReceipt.Status.ACCEPTED);
                assertThat(receipt.bundleId()).isPresent();
                assertThat(store.replayBundle(receipt.bundleId().orElseThrow())).isEmpty();
            } finally {
                releaseWrite.countDown();
                collector.stop();
            }
        }
    }

    @Test
    void lifecycleListenersRunOnDispatcherThread(@TempDir Path dir) throws Exception {
        SystemEvidenceClock clock = new SystemEvidenceClock();
        try (LocalEvidenceStore store = LocalEvidenceStore.open(StorageConfig.builder(dir).build(), clock)) {
            AsyncBatchingEvidenceCollector collector = new AsyncBatchingEvidenceCollector(
                16, 1, Duration.ofMillis(10), Duration.ofSeconds(2), store, clock,
                new UuidIdGenerator(), new CollectorHealthMetrics());
            List<String> threads = new CopyOnWriteArrayList<>();
            CountDownLatch persisted = new CountDownLatch(1);
            collector.addBundleLifecycleListener(event -> {
                threads.add(Thread.currentThread().getName());
                if (event.phase() == BundleLifecycleEvent.Phase.PERSISTED) persisted.countDown();
            });
            collector.start();
            try {
                assertThat(collector.submit(event("dispatcher-event", clock.now()))).isTrue();
                collector.flushNow();
                store.flushAndSync();
                assertThat(persisted.await(5, TimeUnit.SECONDS)).isTrue();
                assertThat(threads).isNotEmpty().allMatch(name -> name.equals("devscope-lifecycle-dispatcher"));
            } finally {
                collector.stop();
            }
        }
    }

    @Test
    void publishesBundleIdOnlyAsPersistedAfterStorageCompletion(@TempDir Path dir) throws Exception {
        SystemEvidenceClock clock = new SystemEvidenceClock();
        try (LocalEvidenceStore store = LocalEvidenceStore.open(StorageConfig.builder(dir).build(), clock)) {
            AsyncBatchingEvidenceCollector collector = new AsyncBatchingEvidenceCollector(
                16, 1, Duration.ofMillis(10), Duration.ofSeconds(2), store, clock,
                new UuidIdGenerator(), new CollectorHealthMetrics()
            );
            List<BundleLifecycleEvent> lifecycle = new CopyOnWriteArrayList<>();
            CountDownLatch writeStarted = new CountDownLatch(1);
            CountDownLatch releaseWrite = new CountDownLatch(1);
            store.setBeforeBundleWriteHook(() -> {
                writeStarted.countDown();
                try {
                    releaseWrite.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            collector.addBundleLifecycleListener(lifecycle::add);
            collector.start();
            try {
                assertThat(collector.submit(event("handoff-event", clock.now()))).isTrue();
                assertThat(writeStarted.await(5, TimeUnit.SECONDS)).isTrue();
                assertThat(lifecycle).anySatisfy(e -> assertThat(e.phase())
                    .isEqualTo(BundleLifecycleEvent.Phase.ACCEPTED));
                assertThat(lifecycle).noneMatch(e -> e.phase() == BundleLifecycleEvent.Phase.PERSISTED);

                releaseWrite.countDown();
                collector.flushNow();
                store.flushAndSync();

                BundleLifecycleEvent persisted = lifecycle.stream()
                    .filter(e -> e.phase() == BundleLifecycleEvent.Phase.PERSISTED)
                    .findFirst().orElseThrow();
                assertThat(persisted.bundleId()).isNotBlank();
                assertThat(store.replayBundle(persisted.bundleId())).isPresent();
            } finally {
                releaseWrite.countDown();
                collector.stop();
            }
        }
    }

    @Test
    void reportsPersistenceFailureWithoutFalseSuccess(@TempDir Path dir) throws Exception {
        SystemEvidenceClock clock = new SystemEvidenceClock();
        try (LocalEvidenceStore store = LocalEvidenceStore.open(StorageConfig.builder(dir).build(), clock)) {
            store.setSimulateSyncFailure(true);
            AsyncBatchingEvidenceCollector collector = new AsyncBatchingEvidenceCollector(
                16, 1, Duration.ofMillis(10), Duration.ofSeconds(2), store, clock,
                new UuidIdGenerator(), new CollectorHealthMetrics()
            );
            List<BundleLifecycleEvent> lifecycle = new CopyOnWriteArrayList<>();
            collector.addBundleLifecycleListener(lifecycle::add);
            collector.start();
            try {
                assertThat(collector.submit(event("failed-event", clock.now()))).isTrue();
                collector.flushNow();
                store.flushAndSync();
                assertThat(lifecycle).anySatisfy(e -> assertThat(e.phase())
                    .isEqualTo(BundleLifecycleEvent.Phase.FAILED));
                assertThat(lifecycle).noneMatch(e -> e.phase() == BundleLifecycleEvent.Phase.PERSISTED);
            } finally {
                collector.stop();
            }
        }
    }

    @Test
    void publishesDistinctPersistedIdsForMultipleBundles(@TempDir Path dir) throws Exception {
        SystemEvidenceClock clock = new SystemEvidenceClock();
        try (LocalEvidenceStore store = LocalEvidenceStore.open(StorageConfig.builder(dir).build(), clock)) {
            AsyncBatchingEvidenceCollector collector = new AsyncBatchingEvidenceCollector(
                16, 1, Duration.ofMillis(10), Duration.ofSeconds(2), store, clock,
                new UuidIdGenerator(), new CollectorHealthMetrics()
            );
            List<BundleLifecycleEvent> lifecycle = new CopyOnWriteArrayList<>();
            CountDownLatch persisted = new CountDownLatch(2);
            collector.addBundleLifecycleListener(event -> {
                if (event.phase() == BundleLifecycleEvent.Phase.PERSISTED) {
                    persisted.countDown();
                }
            });
            collector.addBundleLifecycleListener(lifecycle::add);
            collector.start();
            try {
                assertThat(collector.submit(event("multi-1", clock.now()))).isTrue();
                collector.flushNow();
                store.flushAndSync();
                assertThat(collector.submit(event("multi-2", clock.now()))).isTrue();
                collector.flushNow();
                store.flushAndSync();
                assertThat(persisted.await(5, TimeUnit.SECONDS)).isTrue();

                List<String> ids = lifecycle.stream()
                    .filter(e -> e.phase() == BundleLifecycleEvent.Phase.PERSISTED)
                    .map(BundleLifecycleEvent::bundleId)
                    .toList();
                assertThat(ids).hasSize(2).doesNotHaveDuplicates();
                for (String id : ids) {
                    assertThat(store.replayBundle(id)).isPresent();
                }
            } finally {
                collector.stop();
            }
        }
    }

    @Test
    void storageQueueFullRejectionsPropagateIntoSubsequentCompletenessMetadata(@TempDir Path dir) throws Exception {
        SystemEvidenceClock clock = new SystemEvidenceClock();
        List<String> generatedIds = new ArrayList<>();
        UuidIdGenerator delegateIdGen = new UuidIdGenerator();
        IdGenerator idGen = () -> {
            String id = delegateIdGen.newEventId();
            generatedIds.add(id);
            return id;
        };

        // Hold the first storage write so the following producer burst encounters the
        // storage event budget; collector poll/drain grouping remains asynchronous.
        StorageConfig storageConfig = StorageConfig.builder(dir)
            .maxWriteQueueCapacity(10)
            .maxWriteQueueEvents(3)
            .build();

        try (LocalEvidenceStore store = LocalEvidenceStore.open(storageConfig, clock)) {
            CollectorHealthMetrics metrics = new CollectorHealthMetrics();
            CountDownLatch firstWriteStarted = new CountDownLatch(1);
            CountDownLatch releaseFirstWrite = new CountDownLatch(1);
            AtomicBoolean firstWrite = new AtomicBoolean(true);
            store.setBeforeBundleWriteHook(() -> {
                if (firstWrite.compareAndSet(true, false)) {
                    firstWriteStarted.countDown();
                    try {
                        releaseFirstWrite.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
            });
            AsyncBatchingEvidenceCollector collector = new AsyncBatchingEvidenceCollector(
                64,
                5,
                Duration.ofMillis(20),
                Duration.ofMillis(500),
                store,
                clock,
                idGen,
                metrics
            );
            collector.start();
            try {
                assertThat(collector.submit(event("ev-rej-0", clock.now()))).isTrue();
                assertThat(firstWriteStarted.await(5, TimeUnit.SECONDS)).isTrue();
                for (int i = 1; i < 5; i++) {
                    assertThat(collector.submit(event("ev-rej-" + i, clock.now()))).isTrue();
                }
                releaseFirstWrite.countDown();
                collector.flushNow();
                store.flushAndSync();

                CollectorHealthMetrics.Snapshot afterReject = metrics.snapshot();
                long rejectedCount = afterReject.collectorStorageRejectedQueueFull();
                // The first batch is deliberately synchronized, but the collector may have
                // admitted part of the producer burst before the storage-budget rejection.
                // Assert the observed rejected events are propagated, without assuming a
                // particular collector poll/drain grouping.
                assertThat(rejectedCount).isGreaterThan(0L);
                assertThat(collector.pendingUnpersistedLosses()).isEqualTo(rejectedCount);

                // Now submit a smaller batch of 2 events (<= 3) which storage accepts; it must carry the lost events
                for (int i = 0; i < 2; i++) {
                    assertThat(collector.submit(event("ev-ok-" + i, clock.now()))).isTrue();
                }
                collector.flushNow();
                store.flushAndSync();

                assertThat(collector.pendingUnpersistedLosses()).isZero();
                List<EvidenceEvent> stored = store.query(EvidenceQuery.builder().limit(20).build()).events();
                assertThat(stored.stream().map(EvidenceEvent::eventId))
                    .contains("ev-ok-0", "ev-ok-1");

                List<EvidenceBundle> replayedBundles = new ArrayList<>();
                for (String id : generatedIds) {
                    store.replayBundle(id).ifPresent(replayedBundles::add);
                }
                assertThat(replayedBundles).anySatisfy(replayed -> {
                    assertThat(replayed.completeness().droppedEventCount()).isGreaterThanOrEqualTo(rejectedCount);
                    assertThat(replayed.completeness().queueOverflowCount()).isGreaterThanOrEqualTo(rejectedCount);
                    assertThat(replayed.completeness().missingSources()).contains("storage-queue-full");
                    assertThat(replayed.completeness().isFullyComplete()).isFalse();
                });
            } finally {
                collector.stop();
            }
        }
    }

    @Test
    void storageUnavailablePreservesOutOfBandLossStateWithoutClaimingPersisted(@TempDir Path dir) throws Exception {
        SystemEvidenceClock clock = new SystemEvidenceClock();
        List<String> generatedIds = new ArrayList<>();
        UuidIdGenerator delegateIdGen = new UuidIdGenerator();
        IdGenerator idGen = () -> {
            String id = delegateIdGen.newEventId();
            generatedIds.add(id);
            return id;
        };
        LocalEvidenceStore closedStore = LocalEvidenceStore.open(StorageConfig.builder(dir).build(), clock);
        closedStore.close();

        CollectorHealthMetrics metrics = new CollectorHealthMetrics();
        AsyncBatchingEvidenceCollector collector = new AsyncBatchingEvidenceCollector(
            16,
            4,
            Duration.ofMillis(20),
            Duration.ofMillis(300),
            closedStore,
            clock,
            idGen,
            metrics
        );
        collector.start();
        try {
            assertThat(collector.submit(event("ev-1", clock.now()))).isTrue();
            assertThat(collector.submit(event("ev-2", clock.now()))).isTrue();
            collector.flushNow();

            CollectorHealthMetrics.Snapshot snap = metrics.snapshot();
            assertThat(snap.collectorStorageRejectedShuttingDown()).isEqualTo(2L);
            assertThat(snap.totalCollectorDrops()).isEqualTo(2L);
            assertThat(collector.pendingUnpersistedLosses()).isEqualTo(2L);
        } finally {
            collector.stop();
        }
    }

    @Test
    void unexpectedCollectorExceptionTransitionsToFailedAndAccountsForPendingEvents(@TempDir Path dir) throws Exception {
        SystemEvidenceClock clock = new SystemEvidenceClock();
        AtomicInteger idCalls = new AtomicInteger();
        IdGenerator failingIdGen = new IdGenerator() {
            private final UuidIdGenerator delegate = new UuidIdGenerator();

            @Override
            public String newEventId() {
                if (idCalls.incrementAndGet() >= 1) {
                    throw new IllegalStateException("Simulated collector ID failure");
                }
                return delegate.newEventId();
            }
        };

        try (LocalEvidenceStore store = LocalEvidenceStore.open(StorageConfig.builder(dir).build(), clock)) {
            CollectorHealthMetrics metrics = new CollectorHealthMetrics();
            AsyncBatchingEvidenceCollector collector = new AsyncBatchingEvidenceCollector(
                16,
                4,
                Duration.ofMillis(20),
                Duration.ofMillis(300),
                store,
                clock,
                failingIdGen,
                metrics
            );
            collector.start();
            try {
                collector.submit(event("ev-fail-1", clock.now()));
                collector.submit(event("ev-fail-2", clock.now()));

                long deadline = System.nanoTime() + Duration.ofSeconds(2).toNanos();
                while (collector.state() != AsyncBatchingEvidenceCollector.CollectorState.FAILED
                    && System.nanoTime() < deadline) {
                    Thread.sleep(10);
                }

                assertThat(collector.state()).isEqualTo(AsyncBatchingEvidenceCollector.CollectorState.FAILED);
                assertThat(collector.lastFailureSummary()).isPresent();
                assertThat(collector.lastFailureSummary().orElseThrow()).contains("Simulated collector ID failure");
                assertThat(collector.isRunning()).isFalse();

                // Subsequent submissions must be rejected as non-accepting (not queue-full)
                assertThat(collector.submit(event("ev-after-fail", clock.now()))).isFalse();

                CollectorHealthMetrics.Snapshot snap = metrics.snapshot();
                assertThat(snap.collectorThreadFailures()).isEqualTo(1L);
                assertThat(snap.collectorInvalidOrFailed()).isEqualTo(2L);
                assertThat(snap.collectorDroppedShuttingDown()).isEqualTo(1L);
                assertThat(collector.pendingUnpersistedLosses()).isEqualTo(2L);
            } finally {
                collector.stop();
            }
        }
    }

    @Test
    void shutdownWithPendingEventsTracksShutdownDropsAndTransitionsToStopped(@TempDir Path dir) throws Exception {
        SystemEvidenceClock clock = new SystemEvidenceClock();
        List<String> generatedIds = new ArrayList<>();
        UuidIdGenerator delegateIdGen = new UuidIdGenerator();
        IdGenerator idGen = () -> {
            String id = delegateIdGen.newEventId();
            generatedIds.add(id);
            return id;
        };
        try (LocalEvidenceStore store = LocalEvidenceStore.open(StorageConfig.builder(dir).build(), clock)) {
            CollectorHealthMetrics metrics = new CollectorHealthMetrics();
            AsyncBatchingEvidenceCollector collector = new AsyncBatchingEvidenceCollector(
                32,
                8,
                Duration.ofMillis(20),
                Duration.ofMillis(300),
                store,
                clock,
                idGen,
                metrics
            );
            collector.start();
            assertThat(collector.state()).isEqualTo(AsyncBatchingEvidenceCollector.CollectorState.RUNNING);
            for (int i = 0; i < 6; i++) {
                assertThat(collector.submit(event("ev-sd-" + i, clock.now()))).isTrue();
            }
            collector.stop();

            assertThat(collector.state()).isEqualTo(AsyncBatchingEvidenceCollector.CollectorState.STOPPED);
            assertThat(collector.submit(event("ev-post-stop", clock.now()))).isFalse();

            CollectorHealthMetrics.Snapshot snap = metrics.snapshot();
            assertThat(snap.collectorAttempted()).isEqualTo(7L);
            assertThat(snap.collectorAccepted()).isEqualTo(6L);
            assertThat(snap.collectorDroppedShuttingDown()).isEqualTo(1L);
            assertThat(snap.collectorDroppedQueueFull()).isZero();
        }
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
