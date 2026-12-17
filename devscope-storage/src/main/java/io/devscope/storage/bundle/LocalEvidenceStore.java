package io.devscope.storage.bundle;

import io.devscope.api.capture.BundleLifecycleEvent;
import io.devscope.core.time.EvidenceClock;
import io.devscope.evidence.model.EvidenceBundle;
import io.devscope.evidence.model.EvidenceEvent;
import io.devscope.evidence.model.EvidenceValidator;
import io.devscope.storage.config.DuplicateEventPolicy;
import io.devscope.storage.config.PlatformStoragePathProvider;
import io.devscope.storage.config.StorageConfig;
import io.devscope.storage.config.SyncMode;
import io.devscope.storage.index.EventIndexEntry;
import io.devscope.storage.index.LocalMetadataIndex;
import io.devscope.storage.query.EvidenceQuery;
import io.devscope.storage.query.EvidenceQueryResult;
import io.devscope.storage.query.EvidenceQueryService;
import io.devscope.storage.query.BoundedBundleReplay;
import io.devscope.storage.query.BoundedBundleReplaySource;
import io.devscope.storage.query.ReplayBudget;
import io.devscope.storage.query.BundleAvailability;
import io.devscope.storage.query.EvidenceBundleCatalog;
import io.devscope.storage.query.LocalEvidenceBundleCatalog;
import io.devscope.storage.retention.RetentionEnforcer;
import io.devscope.storage.retention.SegmentPinRegistry;
import io.devscope.storage.retention.StorageHealthMetrics;
import io.devscope.storage.segment.JsonRecordPayloadCodec;
import io.devscope.storage.segment.RecordPayloadCodec;
import io.devscope.storage.segment.SegmentFormat;
import io.devscope.storage.segment.SegmentRecovery;
import io.devscope.storage.segment.SegmentWriter;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.channels.ClosedByInterruptException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Bounded, crash-safe local evidence storage and query coordinator.
 * Performs no synchronous disk I/O on caller threads, surfaces all queue/disk losses via
 * {@link StorageHealthMetrics}, and enforces bounded shutdown draining.
 */
public final class LocalEvidenceStore implements Closeable, BoundedBundleReplaySource {

    public enum EnqueueResult {
        ACCEPTED_IN_QUEUE,
        REJECTED_QUEUE_FULL,
        REJECTED_SHUTTING_DOWN
    }

    private final StorageConfig config;
    private final PlatformStoragePathProvider paths;
    private final EvidenceClock clock;
    private final RecordPayloadCodec codec;
    private final EvidenceValidator validator;
    private final LocalMetadataIndex index;
    private final SegmentPinRegistry pinRegistry;
    private final StorageHealthMetrics metrics;
    private final RetentionEnforcer retentionEnforcer;
    private final EvidenceQueryService queryService;
    private final EvidenceBundleCatalog bundleCatalog;
    private final List<SegmentRecovery.RecoveryWarning> recoveryWarnings;

    private final ArrayBlockingQueue<EvidenceBundle> writeQueue;
    private final ConcurrentHashMap<String, Consumer<BundleLifecycleEvent>> completionCallbacks = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, BundleAvailability> bundleAvailability = new ConcurrentHashMap<>();
    private final ReentrantLock admissionLock = new ReentrantLock();
    private final AtomicLong queuedEventCount = new AtomicLong(0);
    private final AtomicLong inFlightEventCount = new AtomicLong(0);
    private final AtomicBoolean accepting = new AtomicBoolean(true);
    private final AtomicBoolean closeStarted = new AtomicBoolean(false);
    private final AtomicBoolean abortDrain = new AtomicBoolean(false);
    private final AtomicBoolean writerBusy = new AtomicBoolean(false);
    private final CountDownLatch writerExitedLatch = new CountDownLatch(1);
    private final CountDownLatch closeCompletedLatch = new CountDownLatch(1);
    private final AtomicReference<IOException> writerCloseException = new AtomicReference<>();
    private final AtomicReference<IOException> closeFailure = new AtomicReference<>();
    private final Thread writerThread;
    private final List<RetentionEnforcer.ClosedSegmentInfo> closedSegments = new ArrayList<>();

    private SegmentWriter activeWriter;
    private long nextSegmentId;
    // Accessed only by writerThread. For FSYNC_ON_ROTATION_AND_SHUTDOWN, appended records are
    // not counted as persisted until the active segment's force(true) succeeds during sealing.
    private long activeSegmentUnconfirmedRecords;
    private final List<String> activeSegmentUnconfirmedBundles = new ArrayList<>();
    private Instant activeSegmentCreatedAt;
    private volatile boolean simulateDiskFull;
    private volatile boolean simulateSyncFailure;
    private volatile Runnable beforeBundleWriteHook;
    private final AtomicInteger simulateWriteFailureAfterRecords = new AtomicInteger(-1);

    private LocalEvidenceStore(
        StorageConfig config,
        PlatformStoragePathProvider paths,
        EvidenceClock clock,
        RecordPayloadCodec codec,
        LocalMetadataIndex index,
        SegmentPinRegistry pinRegistry,
        StorageHealthMetrics metrics,
        SegmentRecovery.RecoveryResult recovery
    ) throws IOException {
        this.config = config;
        this.paths = paths;
        this.clock = clock;
        this.codec = codec;
        this.validator = new EvidenceValidator();
        this.index = index;
        this.pinRegistry = pinRegistry;
        this.metrics = metrics;
        this.recoveryWarnings = recovery.warnings();
        this.retentionEnforcer = new RetentionEnforcer(config, pinRegistry, index, metrics);
        this.queryService = new EvidenceQueryService(
            paths, index, codec, pinRegistry, metrics, recoveryWarnings,
            config.maxRecordPayloadBytes(), config.maxResultsPerQuery()
        );
        for (SegmentRecovery.RecoveredSegment segment : recovery.segments()) {
            for (var raw : segment.records()) {
                if (raw.recordType() == SegmentFormat.RECORD_TYPE_BUNDLE_META) {
                    try {
                        EvidenceBundle meta = codec.decodeBundleMeta(raw.payload());
                        bundleAvailability.put(meta.bundleId(), segment.sealed()
                            ? BundleAvailability.PERSISTED : BundleAvailability.RECOVERED_REPLAYABLE);
                    } catch (RuntimeException ex) {
                        throw new IOException("Unable to decode recovered bundle metadata", ex);
                    }
                }
            }
        }
        this.bundleCatalog = new LocalEvidenceBundleCatalog(
            paths, index, codec, pinRegistry, config.maxRecordPayloadBytes(),
            () -> Map.copyOf(bundleAvailability), () -> recoveryWarnings,
            () -> !closeStarted.get()
        );
        this.writeQueue = new ArrayBlockingQueue<>(config.maxWriteQueueCapacity());

        long maxSegId = 0L;
        for (SegmentRecovery.RecoveredSegment seg : recovery.segments()) {
            maxSegId = Math.max(maxSegId, seg.header().segmentId());
            if (seg.sealed()) {
                closedSegments.add(new RetentionEnforcer.ClosedSegmentInfo(
                    seg.header().segmentId(),
                    seg.path(),
                    Instant.ofEpochMilli(seg.header().createdAtEpochMillis())
                ));
            } else if (activeWriter == null) {
                activeWriter = SegmentWriter.openExistingActive(
                    seg.path(),
                    seg.header().segmentId(),
                    seg.validEndOffset(),
                    seg.records().size(),
                    config.maxRecordPayloadBytes()
                );
                activeSegmentCreatedAt = Instant.ofEpochMilli(seg.header().createdAtEpochMillis());
            } else {
                closedSegments.add(new RetentionEnforcer.ClosedSegmentInfo(
                    seg.header().segmentId(),
                    seg.path(),
                    Instant.ofEpochMilli(seg.header().createdAtEpochMillis())
                ));
            }
        }
        this.nextSegmentId = maxSegId + 1L;
        if (activeWriter == null) {
            Instant now = clock.now();
            this.activeWriter = SegmentWriter.createNew(
                paths.segmentsDir(), nextSegmentId++, now.toEpochMilli(), config.maxRecordPayloadBytes()
            );
            this.activeSegmentCreatedAt = now;
        }

        this.writerThread = new Thread(this::runWriterLoop, "devscope-storage-writer");
        this.writerThread.setDaemon(true);
        this.writerThread.start();
    }

    public static LocalEvidenceStore open(StorageConfig config, EvidenceClock clock) throws IOException {
        return open(config, clock, new JsonRecordPayloadCodec());
    }

    public static LocalEvidenceStore open(
        StorageConfig config,
        EvidenceClock clock,
        RecordPayloadCodec codec
    ) throws IOException {
        Objects.requireNonNull(config, "config must not be null");
        Objects.requireNonNull(clock, "clock must not be null");
        Objects.requireNonNull(codec, "codec must not be null");

        PlatformStoragePathProvider paths = new PlatformStoragePathProvider(config.baseDirectory());
        paths.ensureDirectories();

        SegmentRecovery.RecoveryResult recovery = new SegmentRecovery(config.maxRecordPayloadBytes()).recover(paths);
        LocalMetadataIndex index = new LocalMetadataIndex();
        index.rebuildFromRecoveredSegments(recovery.segments(), codec);

        return new LocalEvidenceStore(
            config, paths, clock, codec, index,
            new SegmentPinRegistry(), new StorageHealthMetrics(), recovery
        );
    }

    public EnqueueResult submitBundle(EvidenceBundle bundle) {
        return submitBundle(bundle, ignored -> { });
    }

    /**
     * Enqueues a bundle and invokes the completion callback on the storage writer thread (or
     * synchronously for admission rejection). The callback is invoked exactly once. Persistence
     * is reported only after the bundle records have been written, synced and indexed.
     */
    public EnqueueResult submitBundle(
        EvidenceBundle bundle,
        Consumer<BundleLifecycleEvent> completion
    ) {
        Objects.requireNonNull(bundle, "bundle must not be null");
        Objects.requireNonNull(completion, "completion must not be null");
        validator.validateBundle(bundle);
        long eventCount = Math.max(1L, bundle.events().size());
        metrics.recordAttempted(eventCount);
        admissionLock.lock();
        try {
            if (!accepting.get()) {
                metrics.recordRejectedShuttingDown(eventCount);
                notifyCompletion(completion, BundleLifecycleEvent.dropped(bundle.bundleId()));
                return EnqueueResult.REJECTED_SHUTTING_DOWN;
            }
            if (!tryReserveEventBudget(eventCount)) {
                metrics.recordRejectedQueueFull(eventCount);
                notifyCompletion(completion, BundleLifecycleEvent.dropped(bundle.bundleId()));
                return EnqueueResult.REJECTED_QUEUE_FULL;
            }
            completionCallbacks.put(bundle.bundleId(), completion);
            if (!writeQueue.offer(bundle)) {
                queuedEventCount.addAndGet(-eventCount);
                completionCallbacks.remove(bundle.bundleId(), completion);
                metrics.recordRejectedQueueFull(eventCount);
                notifyCompletion(completion, BundleLifecycleEvent.dropped(bundle.bundleId()));
                return EnqueueResult.REJECTED_QUEUE_FULL;
            }
            metrics.recordAcceptedToQueue(eventCount);
            notifyCompletion(completion, BundleLifecycleEvent.accepted(bundle.bundleId()));
            return EnqueueResult.ACCEPTED_IN_QUEUE;
        } finally {
            admissionLock.unlock();
        }
    }

    private boolean tryReserveEventBudget(long eventCount) {
        long limit = config.maxWriteQueueEvents();
        while (true) {
            long current = queuedEventCount.get();
            if (current + eventCount > limit) {
                return false;
            }
            if (queuedEventCount.compareAndSet(current, current + eventCount)) {
                return true;
            }
        }
    }

    public EvidenceQueryResult query(EvidenceQuery query) throws IOException {
        return queryService.query(query);
    }

    public Optional<EvidenceBundle> replayBundle(String bundleId) throws IOException {
        return queryService.replayBundle(bundleId);
    }

    /** Performs a bounded, read-only replay without changing the historical replay contract. */
    @Override
    public BoundedBundleReplay replayBundle(String bundleId, ReplayBudget budget) throws IOException {
        return queryService.replayBundle(bundleId, budget);
    }

    public StorageHealthMetrics.Snapshot healthMetrics() {
        return metrics.snapshot();
    }

    public List<SegmentRecovery.RecoveryWarning> recoveryWarnings() {
        return recoveryWarnings;
    }

    public EvidenceBundleCatalog bundleCatalog() {
        return bundleCatalog;
    }

    public SegmentPinRegistry pinRegistry() {
        return pinRegistry;
    }

    public void setSimulateDiskFull(boolean simulateDiskFull) {
        this.simulateDiskFull = simulateDiskFull;
    }

    public void setSimulateSyncFailure(boolean simulateSyncFailure) {
        this.simulateSyncFailure = simulateSyncFailure;
    }

    public void setSimulateWriteFailureAfterRecords(int recordCount) {
        this.simulateWriteFailureAfterRecords.set(recordCount);
    }

    public void setBeforeBundleWriteHook(Runnable beforeBundleWriteHook) {
        this.beforeBundleWriteHook = beforeBundleWriteHook;
    }

    public long queuedEventCount() {
        return queuedEventCount.get();
    }

    public long inFlightEventCount() {
        return inFlightEventCount.get();
    }

    public void flushAndSync() throws InterruptedException {
        long deadline = System.nanoTime() + config.shutdownFlushTimeout().toNanos();
        while ((!writeQueue.isEmpty() || writerBusy.get() || inFlightEventCount.get() > 0L)
            && System.nanoTime() < deadline) {
            Thread.sleep(5);
        }
    }

    @Override
    public void close() throws IOException {
        if (!closeStarted.compareAndSet(false, true)) {
            boolean interrupted = false;
            while (true) {
                try {
                    closeCompletedLatch.await();
                    break;
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
            IOException failure = closeFailure.get();
            if (failure != null) {
                throw new IOException("Storage writer shutdown failed", failure);
            }
            return;
        }

        boolean callerInterrupted = false;
        try {
            // Serialize the admission cutoff with submitBundle so no accepted write can appear
            // after the writer observes an empty queue and begins shutdown.
            admissionLock.lock();
            try {
                accepting.set(false);
            } finally {
                admissionLock.unlock();
            }

            // This is a bounded drain opportunity, not permission for the caller to close the
            // writer's channel. On expiry, interrupt/cancel the writer and wait for its owner to
            // account for abandoned work and seal the segment. This may exceed the drain deadline
            // if an in-flight filesystem operation cannot be interrupted safely.
            long timeoutNanos = config.shutdownFlushTimeout().toNanos();
            try {
                boolean drainedCleanly = writerExitedLatch.await(timeoutNanos, TimeUnit.NANOSECONDS);
                if (!drainedCleanly) {
                    abortDrain.set(true);
                    writerThread.interrupt();
                }
            } catch (InterruptedException e) {
                callerInterrupted = true;
                abortDrain.set(true);
                writerThread.interrupt();
            }

            // Only the writer thread owns activeWriter. Joining its completion before returning
            // prevents any append from racing with sealing or a subsequent store open.
            while (true) {
                try {
                    writerExitedLatch.await();
                    break;
                } catch (InterruptedException e) {
                    callerInterrupted = true;
                    abortDrain.set(true);
                    writerThread.interrupt();
                }
            }

            IOException closeEx = writerCloseException.get();
            if (closeEx != null) {
                closeFailure.compareAndSet(null, closeEx);
                throw closeEx;
            }
        } finally {
            closeCompletedLatch.countDown();
            if (callerInterrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void runWriterLoop() {
        List<EvidenceBundle> batch = new ArrayList<>(config.writeBatchSize());
        try {
            while (!abortDrain.get() && (accepting.get() || !writeQueue.isEmpty())) {
                // Mark the dequeue/persist window before polling. Otherwise flushAndSync can
                // observe an empty queue in the gap after poll() and before the old busy flag
                // was set, returning while the writer still owns an unindexed bundle.
                writerBusy.set(true);
                EvidenceBundle first;
                try {
                    first = writeQueue.poll(10, TimeUnit.MILLISECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
                if (first == null) {
                    writerBusy.set(false);
                    continue;
                }
                try {
                    batch.clear();
                    batch.add(first);
                    writeQueue.drainTo(batch, config.writeBatchSize() - 1);
                    long batchEvents = 0L;
                    for (EvidenceBundle b : batch) {
                        long bundleEvents = Math.max(1L, b.events().size());
                        queuedEventCount.addAndGet(-bundleEvents);
                        batchEvents += bundleEvents;
                    }
                    inFlightEventCount.addAndGet(batchEvents);
                    persistBatch(batch);
                    batch.clear();
                } finally {
                    writerBusy.set(false);
                }
            }
        } finally {
            // Runtime failures are handled per bundle. Any remaining in-flight count indicates
            // an abnormal exit before a bundle could be classified; do not claim it persisted.
            long abandonedInFlight = inFlightEventCount.getAndSet(0L);
            if (abandonedInFlight > 0L) {
                metrics.recordDroppedOnShutdown(abandonedInFlight);
            }
            // Drain any remaining queued bundles into droppedOnShutdown
            long undrained = 0L;
            EvidenceBundle rem;
            while ((rem = writeQueue.poll()) != null) {
                long count = Math.max(1L, rem.events().size());
                queuedEventCount.addAndGet(-count);
                undrained += count;
                notifyBundleCompletion(rem.bundleId(), BundleLifecycleEvent.dropped(rem.bundleId()));
            }
            if (undrained > 0) {
                metrics.recordDroppedOnShutdown(undrained);
            }

            // FileChannel treats an interrupt during I/O as cancellation and closes its channel.
            // Temporarily clear a cooperative shutdown interrupt for the footer/force, then retain
            // the interrupt status when the writer terminates.
            boolean writerInterrupted = Thread.interrupted();
            try {
                if (activeWriter != null) {
                    try {
                        activeWriter.close();
                        confirmActiveSegmentDurability();
                    } catch (IOException ex) {
                        accountUnconfirmedSegmentRecords(abortDrain.get());
                        // Cancellation may have already closed the channel. Recovery retains the
                        // valid prefix, so expected ClosedByInterruptException is not a close
                        // failure; unrelated I/O failures remain visible to the caller.
                        if (!(abortDrain.get() && ex instanceof ClosedByInterruptException)) {
                            writerCloseException.compareAndSet(null, ex);
                        }
                    }
                }
            } finally {
                if (writerInterrupted) {
                    Thread.currentThread().interrupt();
                }
                writerExitedLatch.countDown();
            }
        }
    }

    private void persistBatch(List<EvidenceBundle> batch) {
        for (int i = 0; i < batch.size(); i++) {
            if (abortDrain.get() || Thread.currentThread().isInterrupted()) {
                long remaining = 0L;
                for (int j = i; j < batch.size(); j++) {
                    long bundleEvents = Math.max(1L, batch.get(j).events().size());
                    remaining += bundleEvents;
                    inFlightEventCount.addAndGet(-bundleEvents);
                }
                if (remaining > 0) {
                    metrics.recordDroppedOnShutdown(remaining);
                }
                for (int j = i; j < batch.size(); j++) {
                    EvidenceBundle abandoned = batch.get(j);
                    notifyBundleCompletion(abandoned.bundleId(), BundleLifecycleEvent.dropped(abandoned.bundleId()));
                }
                break;
            }
            EvidenceBundle bundle = batch.get(i);
            long bundleEvents = Math.max(1L, bundle.events().size());
            int nonNewProcessed = 0;
            int newWritten = 0;
            try {
                Runnable hook = beforeBundleWriteHook;
                if (hook != null) {
                    hook.run();
                }
                if (abortDrain.get() || Thread.currentThread().isInterrupted()) {
                    metrics.recordDroppedOnShutdown(bundleEvents);
                    notifyBundleCompletion(bundle.bundleId(), BundleLifecycleEvent.dropped(bundle.bundleId()));
                    continue;
                }
                if (isDiskLowOrFull()) {
                    retentionEnforcer.enforce(closedSegments, clock.now());
                    if (isDiskLowOrFull()) {
                        metrics.recordRejectedDiskFull(bundleEvents);
                        notifyBundleCompletion(bundle.bundleId(), BundleLifecycleEvent.failed(
                            bundle.bundleId(), new IOException("Insufficient storage space")));
                        continue;
                    }
                }
                if (activeWriter.currentOffset() >= config.maxSegmentSizeBytes()) {
                    rotateSegment();
                }

                byte[] metaPayload = codec.encodeBundleMeta(bundle);
                long metaOffset = activeWriter.appendRecord(
                    SegmentFormat.RECORD_TYPE_BUNDLE_META,
                    metaPayload,
                    bundle.createdAt().toEpochMilli()
                );
                index.indexBundleMeta(bundle.bundleId(), activeWriter.segmentId(), metaOffset, bundle.createdAt());

                for (EvidenceEvent event : bundle.events()) {
                    byte[] eventPayload = codec.encodeEvent(bundle.bundleId(), event);
                    int crc = SegmentFormat.crc32c(eventPayload);
                    LocalMetadataIndex.DuplicateCheckResult dup =
                        index.checkDuplicate(event.eventId(), crc, config.duplicateEventPolicy());

                    switch (dup) {
                        case CONFLICTING_PAYLOAD -> {
                            metrics.recordConflictingEventId();
                            metrics.recordRejectedIoError(1);
                            nonNewProcessed++;
                        }
                        case DUPLICATE_REJECTED -> {
                            metrics.recordDuplicateRejected();
                            nonNewProcessed++;
                        }
                        case DUPLICATE_IGNORED -> {
                            metrics.recordDuplicateIgnored();
                            nonNewProcessed++;
                        }
                        case NEW -> {
                            int remainingBeforeFail = simulateWriteFailureAfterRecords.get();
                            if (remainingBeforeFail == 0) {
                                simulateWriteFailureAfterRecords.set(-1);
                                throw new IOException("Simulated partial-bundle write failure");
                            }
                            if (remainingBeforeFail > 0) {
                                simulateWriteFailureAfterRecords.decrementAndGet();
                            }
                            if (activeWriter.currentOffset() >= config.maxSegmentSizeBytes()) {
                                rotateSegment();
                            }
                            long offset = activeWriter.appendRecord(
                                SegmentFormat.RECORD_TYPE_EVENT,
                                eventPayload,
                                event.timing().observedAt().toEpochMilli()
                            );
                            index.indexEvent(EventIndexEntry.from(
                                bundle.bundleId(), activeWriter.segmentId(), offset, crc, event
                            ));
                            newWritten++;
                        }
                    }
                }
                if (simulateSyncFailure) {
                    throw new IOException("Simulated sync failure after record writes");
                }
                activeWriter.sync(config.syncMode());
                index.publishSnapshot();
                if (newWritten > 0 && config.syncMode() != SyncMode.FSYNC_ON_ROTATION_AND_SHUTDOWN) {
                    metrics.recordPersisted(newWritten);
                } else if (newWritten > 0) {
                    activeSegmentUnconfirmedRecords += newWritten;
                }
                if (config.syncMode() != SyncMode.FSYNC_ON_ROTATION_AND_SHUTDOWN) {
                    bundleAvailability.put(bundle.bundleId(), BundleAvailability.PERSISTED);
                    notifyBundleCompletion(bundle.bundleId(), BundleLifecycleEvent.persisted(bundle.bundleId()));
                } else {
                    // Bundle metadata is also part of the segment durability boundary, even when
                    // every event was a duplicate and no new event record was appended.
                    activeSegmentUnconfirmedBundles.add(bundle.bundleId());
                }
                try {
                    retentionEnforcer.enforce(closedSegments, clock.now());
                } catch (IOException ignored) {
                    // Retention cleanup failure must not mark an already-persisted bundle as rejected
                }
            } catch (IOException | RuntimeException ex) {
                bundleAvailability.remove(bundle.bundleId());
                long failedCount = bundle.events().isEmpty()
                    ? 1L
                    : Math.max(0L, bundle.events().size() - nonNewProcessed);
                if (failedCount > 0) {
                    if (abortDrain.get()) {
                        metrics.recordDroppedOnShutdown(failedCount);
                    } else {
                        metrics.recordRejectedIoError(failedCount);
                    }
                }
                notifyBundleCompletion(bundle.bundleId(), abortDrain.get()
                    ? BundleLifecycleEvent.dropped(bundle.bundleId())
                    : BundleLifecycleEvent.failed(bundle.bundleId(), ex));
            } finally {
                inFlightEventCount.addAndGet(-bundleEvents);
            }
        }
    }

    private void notifyBundleCompletion(String bundleId, BundleLifecycleEvent event) {
        Consumer<BundleLifecycleEvent> callback = completionCallbacks.remove(bundleId);
        if (callback != null) {
            notifyCompletion(callback, event);
        }
    }

    private void notifyCompletion(Consumer<BundleLifecycleEvent> callback, BundleLifecycleEvent event) {
        try {
            callback.accept(event);
        } catch (RuntimeException ignored) {
            // Application observers are fail-open and must not disrupt storage persistence.
        }
    }

    private void rotateSegment() throws IOException {
        Path sealedPath = activeWriter.segmentPath();
        long sealedId = activeWriter.segmentId();
        activeWriter.close();
        confirmActiveSegmentDurability();
        closedSegments.add(new RetentionEnforcer.ClosedSegmentInfo(sealedId, sealedPath, activeSegmentCreatedAt));

        Instant now = clock.now();
        activeWriter = SegmentWriter.createNew(
            paths.segmentsDir(), nextSegmentId++, now.toEpochMilli(), config.maxRecordPayloadBytes()
        );
        activeSegmentCreatedAt = now;
    }

    private void confirmActiveSegmentDurability() {
        if (activeSegmentUnconfirmedRecords > 0L) {
            metrics.recordPersisted(activeSegmentUnconfirmedRecords);
            activeSegmentUnconfirmedRecords = 0L;
        }
        if (!activeSegmentUnconfirmedBundles.isEmpty()) {
            List<String> confirmed = new ArrayList<>(activeSegmentUnconfirmedBundles);
            activeSegmentUnconfirmedBundles.clear();
            for (String bundleId : confirmed) {
                bundleAvailability.put(bundleId, BundleAvailability.PERSISTED);
                notifyBundleCompletion(bundleId, BundleLifecycleEvent.persisted(bundleId));
            }
        }
    }

    private void accountUnconfirmedSegmentRecords(boolean shutdownCancellation) {
        if (activeSegmentUnconfirmedRecords > 0L) {
            if (shutdownCancellation) {
                metrics.recordDroppedOnShutdown(activeSegmentUnconfirmedRecords);
            } else {
                metrics.recordRejectedIoError(activeSegmentUnconfirmedRecords);
            }
            activeSegmentUnconfirmedRecords = 0L;
        }
        if (!activeSegmentUnconfirmedBundles.isEmpty()) {
            List<String> unconfirmed = new ArrayList<>(activeSegmentUnconfirmedBundles);
            activeSegmentUnconfirmedBundles.clear();
            for (String bundleId : unconfirmed) {
                notifyBundleCompletion(bundleId, shutdownCancellation
                    ? BundleLifecycleEvent.dropped(bundleId)
                    : BundleLifecycleEvent.failed(bundleId, new IOException("Segment durability confirmation failed")));
            }
        }
    }

    private boolean isDiskLowOrFull() {
        if (simulateDiskFull) {
            return true;
        }
        try {
            FileStore store = Files.getFileStore(paths.segmentsDir());
            return store.getUsableSpace() < config.minFreeDiskBytes();
        } catch (IOException e) {
            return false;
        }
    }
}
