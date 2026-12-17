package io.devscope.storage.retention;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Thread-safe observability counters distinguishing attempted, accepted, persisted, and
 * rejected/dropped writes even when storage itself is unavailable.
 */
public final class StorageHealthMetrics {

    private final AtomicLong attemptedWrites = new AtomicLong();
    private final AtomicLong acceptedToQueue = new AtomicLong();
    private final AtomicLong persistedRecords = new AtomicLong();
    private final AtomicLong rejectedQueueFull = new AtomicLong();
    private final AtomicLong rejectedDiskFull = new AtomicLong();
    private final AtomicLong rejectedIoError = new AtomicLong();
    private final AtomicLong rejectedShuttingDown = new AtomicLong();
    private final AtomicLong duplicateIgnored = new AtomicLong();
    private final AtomicLong duplicateRejected = new AtomicLong();
    private final AtomicLong conflictingEventId = new AtomicLong();
    private final AtomicLong droppedOnShutdown = new AtomicLong();
    private final AtomicLong segmentsDeletedByRetention = new AtomicLong();

    public void recordAttempted(long count) {
        attemptedWrites.addAndGet(count);
    }

    public void recordAcceptedToQueue(long count) {
        acceptedToQueue.addAndGet(count);
    }

    public void recordPersisted(long count) {
        persistedRecords.addAndGet(count);
    }

    public void recordRejectedQueueFull(long count) {
        rejectedQueueFull.addAndGet(count);
    }

    public void recordRejectedDiskFull(long count) {
        rejectedDiskFull.addAndGet(count);
    }

    public void recordRejectedIoError(long count) {
        rejectedIoError.addAndGet(count);
    }

    public void recordRejectedShuttingDown(long count) {
        rejectedShuttingDown.addAndGet(count);
    }

    public void recordDuplicateIgnored() {
        duplicateIgnored.incrementAndGet();
    }

    public void recordDuplicateRejected() {
        duplicateRejected.incrementAndGet();
    }

    public void recordConflictingEventId() {
        conflictingEventId.incrementAndGet();
    }

    public void recordDroppedOnShutdown(long count) {
        droppedOnShutdown.addAndGet(count);
    }

    public void recordSegmentDeleted() {
        segmentsDeletedByRetention.incrementAndGet();
    }

    public Snapshot snapshot() {
        return new Snapshot(
            attemptedWrites.get(),
            acceptedToQueue.get(),
            persistedRecords.get(),
            rejectedQueueFull.get(),
            rejectedDiskFull.get(),
            rejectedIoError.get(),
            rejectedShuttingDown.get(),
            duplicateIgnored.get(),
            duplicateRejected.get(),
            conflictingEventId.get(),
            droppedOnShutdown.get(),
            segmentsDeletedByRetention.get()
        );
    }

    public record Snapshot(
        long attemptedWrites,
        long acceptedToQueue,
        long persistedRecords,
        long rejectedQueueFull,
        long rejectedDiskFull,
        long rejectedIoError,
        long rejectedShuttingDown,
        long duplicateIgnored,
        long duplicateRejected,
        long conflictingEventId,
        long droppedOnShutdown,
        long segmentsDeletedByRetention
    ) {
        public long totalRejectedWrites() {
            return rejectedQueueFull + rejectedDiskFull + rejectedIoError + rejectedShuttingDown;
        }
    }
}
