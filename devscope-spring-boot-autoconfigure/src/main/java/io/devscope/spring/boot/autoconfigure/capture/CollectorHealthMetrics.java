package io.devscope.spring.boot.autoconfigure.capture;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Thread-safe counters for the Stage 4/5A bounded asynchronous collector, kept separate
 * from {@code LocalEvidenceStore} storage counters while accurately surfacing collector-to-storage
 * rejections and out-of-band losses.
 */
public final class CollectorHealthMetrics {

    private final AtomicLong collectorAttempted = new AtomicLong();
    private final AtomicLong collectorAccepted = new AtomicLong();
    private final AtomicLong collectorDroppedQueueFull = new AtomicLong();
    private final AtomicLong collectorDroppedShuttingDown = new AtomicLong();
    private final AtomicLong collectorInvalidOrFailed = new AtomicLong();
    private final AtomicLong collectorDroppedOnShutdown = new AtomicLong();
    private final AtomicLong collectorStorageRejectedQueueFull = new AtomicLong();
    private final AtomicLong collectorStorageRejectedShuttingDown = new AtomicLong();
    private final AtomicLong collectorStorageSubmitFailed = new AtomicLong();
    private final AtomicLong collectorThreadFailures = new AtomicLong();
    private final AtomicLong batchesSubmitted = new AtomicLong();
    private final AtomicLong lifecycleNotificationOverflows = new AtomicLong();

    public void recordAttempted() {
        collectorAttempted.incrementAndGet();
    }

    public void recordAccepted() {
        collectorAccepted.incrementAndGet();
    }

    public void recordDroppedQueueFull() {
        collectorDroppedQueueFull.incrementAndGet();
    }

    public void recordDroppedShuttingDown() {
        collectorDroppedShuttingDown.incrementAndGet();
    }

    public void recordInvalidOrFailed() {
        collectorInvalidOrFailed.incrementAndGet();
    }

    public void recordInvalidOrFailed(long count) {
        if (count > 0) {
            collectorInvalidOrFailed.addAndGet(count);
        }
    }

    public void recordDroppedOnShutdown(long count) {
        if (count > 0) {
            collectorDroppedOnShutdown.addAndGet(count);
        }
    }

    public void recordStorageRejectedQueueFull(long count) {
        if (count > 0) {
            collectorStorageRejectedQueueFull.addAndGet(count);
        }
    }

    public void recordStorageRejectedShuttingDown(long count) {
        if (count > 0) {
            collectorStorageRejectedShuttingDown.addAndGet(count);
        }
    }

    public void recordStorageSubmitFailed(long count) {
        if (count > 0) {
            collectorStorageSubmitFailed.addAndGet(count);
        }
    }

    public void recordCollectorThreadFailure() {
        collectorThreadFailures.incrementAndGet();
    }

    public void recordBatchSubmitted() {
        batchesSubmitted.incrementAndGet();
    }

    public void recordLifecycleNotificationOverflow() {
        lifecycleNotificationOverflows.incrementAndGet();
    }

    public Snapshot snapshot() {
        return new Snapshot(
            collectorAttempted.get(),
            collectorAccepted.get(),
            collectorDroppedQueueFull.get(),
            collectorDroppedShuttingDown.get(),
            collectorInvalidOrFailed.get(),
            collectorDroppedOnShutdown.get(),
            collectorStorageRejectedQueueFull.get(),
            collectorStorageRejectedShuttingDown.get(),
            collectorStorageSubmitFailed.get(),
            collectorThreadFailures.get(),
            batchesSubmitted.get(),
            lifecycleNotificationOverflows.get()
        );
    }

    public record Snapshot(
        long collectorAttempted,
        long collectorAccepted,
        long collectorDroppedQueueFull,
        long collectorDroppedShuttingDown,
        long collectorInvalidOrFailed,
        long collectorDroppedOnShutdown,
        long collectorStorageRejectedQueueFull,
        long collectorStorageRejectedShuttingDown,
        long collectorStorageSubmitFailed,
        long collectorThreadFailures,
        long batchesSubmitted,
        long lifecycleNotificationOverflows
    ) {
        public long totalStorageRejections() {
            return collectorStorageRejectedQueueFull
                + collectorStorageRejectedShuttingDown
                + collectorStorageSubmitFailed;
        }

        public long totalCollectorDrops() {
            return collectorDroppedQueueFull
                + collectorDroppedShuttingDown
                + collectorInvalidOrFailed
                + collectorDroppedOnShutdown
                + totalStorageRejections();
        }
    }
}
