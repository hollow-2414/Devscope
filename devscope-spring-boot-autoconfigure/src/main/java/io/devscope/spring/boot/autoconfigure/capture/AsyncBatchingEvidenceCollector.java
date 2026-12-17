package io.devscope.spring.boot.autoconfigure.capture;

import io.devscope.api.capture.BundleLifecycleEvent;
import io.devscope.api.capture.BundleLifecycleListener;
import io.devscope.api.capture.BundleAdmissionReceipt;
import io.devscope.core.id.IdGenerator;
import io.devscope.core.time.EvidenceClock;
import io.devscope.evidence.completeness.EvidenceCompleteness;
import io.devscope.evidence.model.EvidenceBundle;
import io.devscope.evidence.model.EvidenceEvent;
import io.devscope.evidence.model.EvidenceValidator;
import io.devscope.storage.bundle.LocalEvidenceStore;
import org.springframework.context.SmartLifecycle;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Bounded asynchronous collector that admits sanitized {@link EvidenceEvent}s via
 * non-capacity-waiting {@code ArrayBlockingQueue.offer(...)}, batches them on a dedicated
 * daemon thread, and submits {@link EvidenceBundle}s to {@link LocalEvidenceStore}.
 */
public final class AsyncBatchingEvidenceCollector implements SmartLifecycle, CanonicalEvidenceAdmission.Sink {

    public enum CollectorState {
        CREATED,
        RUNNING,
        STOPPING,
        STOPPED,
        FAILED
    }

    private final ArrayBlockingQueue<EvidenceEvent> queue;
    private final ArrayBlockingQueue<WorkflowSubmission> workflowQueue;
    private final int maxBatchSize;
    private final Duration flushInterval;
    private final Duration shutdownFlushTimeout;
    private final LocalEvidenceStore store;
    private final EvidenceClock clock;
    private final IdGenerator idGenerator;
    private final CollectorHealthMetrics metrics;
    private final EvidenceValidator validator = new EvidenceValidator();

    private final AtomicReference<CollectorState> state = new AtomicReference<>(CollectorState.CREATED);
    private final AtomicReference<String> lastFailureSummary = new AtomicReference<>();
    private final CopyOnWriteArrayList<BundleLifecycleListener> lifecycleListeners = new CopyOnWriteArrayList<>();
    private final ArrayBlockingQueue<BundleLifecycleEvent> lifecycleQueue;
    private final ConcurrentHashMap<String, CompletableFuture<BundleAdmissionReceipt>> admissionReceipts = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, List<CompletableFuture<BundleAdmissionReceipt>>> bundleReceipts = new ConcurrentHashMap<>();
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean accepting = new AtomicBoolean(false);
    private final AtomicBoolean workerBusy = new AtomicBoolean(false);

    private final AtomicLong lastAccountedCollectorDrops = new AtomicLong(0);
    private final AtomicLong lastAccountedQueueOverflows = new AtomicLong(0);
    private final AtomicLong pendingUnpersistedDrops = new AtomicLong(0);
    private final AtomicLong pendingUnpersistedOverflows = new AtomicLong(0);
    private final Set<String> pendingMissingSources = new TreeSet<>();

    private Thread batcherThread;
    private Thread lifecycleThread;
    private final AtomicBoolean lifecycleRunning = new AtomicBoolean(false);

    private record WorkflowSubmission(List<EvidenceEvent> events, Consumer<BundleLifecycleEvent> callback) {
        private WorkflowSubmission {
            events = List.copyOf(events);
            Objects.requireNonNull(callback, "callback must not be null");
        }
    }

    public AsyncBatchingEvidenceCollector(
        int maxQueueSize,
        int maxBatchSize,
        Duration flushInterval,
        Duration shutdownFlushTimeout,
        LocalEvidenceStore store,
        EvidenceClock clock,
        IdGenerator idGenerator,
        CollectorHealthMetrics metrics
    ) {
        if (maxQueueSize <= 0) {
            throw new IllegalArgumentException("maxQueueSize must be > 0");
        }
        if (maxBatchSize <= 0) {
            throw new IllegalArgumentException("maxBatchSize must be > 0");
        }
        this.queue = new ArrayBlockingQueue<>(maxQueueSize);
        this.workflowQueue = new ArrayBlockingQueue<>(maxQueueSize);
        this.lifecycleQueue = new ArrayBlockingQueue<>(maxQueueSize);
        this.maxBatchSize = maxBatchSize;
        this.flushInterval = Objects.requireNonNull(flushInterval, "flushInterval must not be null");
        this.shutdownFlushTimeout = Objects.requireNonNull(shutdownFlushTimeout, "shutdownFlushTimeout must not be null");
        this.store = Objects.requireNonNull(store, "store must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.idGenerator = Objects.requireNonNull(idGenerator, "idGenerator must not be null");
        this.metrics = Objects.requireNonNull(metrics, "metrics must not be null");
    }

    /**
     * Non-capacity-waiting admission. Returns {@code true} if queued, {@code false} if dropped.
     */
    public boolean submit(EvidenceEvent event) {
        return submitInternal(event, null);
    }

    public CompletionStage<BundleAdmissionReceipt> submitWithReceipt(EvidenceEvent event) {
        Objects.requireNonNull(event, "event must not be null");
        CompletableFuture<BundleAdmissionReceipt> receipt = new CompletableFuture<>();
        if (!submitInternal(event, receipt)) {
            return receipt;
        }
        return receipt;
    }

    /**
     * Submits one already-normalized synchronous workflow as one bounded storage unit.
     * The callback is invoked only from the collector/storage lifecycle path.
     */
    public boolean submitWorkflow(List<EvidenceEvent> events, Consumer<BundleLifecycleEvent> callback) {
        Objects.requireNonNull(events, "events must not be null");
        Objects.requireNonNull(callback, "callback must not be null");
        if (events.isEmpty()) {
            return false;
        }
        metrics.recordAttempted();
        if (!accepting.get() || state.get() != CollectorState.RUNNING) {
            metrics.recordDroppedShuttingDown();
            return false;
        }
        if (!workflowQueue.offer(new WorkflowSubmission(events, callback))) {
            metrics.recordDroppedQueueFull();
            return false;
        }
        metrics.recordAccepted();
        return true;
    }

    private boolean submitInternal(EvidenceEvent event, CompletableFuture<BundleAdmissionReceipt> receipt) {
        Objects.requireNonNull(event, "event must not be null");
        if (receipt != null) {
            admissionReceipts.put(event.eventId(), receipt);
        }
        metrics.recordAttempted();
        if (!accepting.get() || state.get() != CollectorState.RUNNING) {
            metrics.recordDroppedShuttingDown();
            if (receipt != null) {
                admissionReceipts.remove(event.eventId());
                receipt.complete(BundleAdmissionReceipt.rejected());
            }
            return false;
        }
        if (!queue.offer(event)) {
            metrics.recordDroppedQueueFull();
            if (receipt != null) {
                admissionReceipts.remove(event.eventId());
                receipt.complete(BundleAdmissionReceipt.rejected());
            }
            return false;
        }
        metrics.recordAccepted();
        return true;
    }

    public void addBundleLifecycleListener(BundleLifecycleListener listener) {
        lifecycleListeners.add(Objects.requireNonNull(listener, "listener must not be null"));
    }

    public void removeBundleLifecycleListener(BundleLifecycleListener listener) {
        lifecycleListeners.remove(Objects.requireNonNull(listener, "listener must not be null"));
    }

    public void flushNow() throws InterruptedException {
        long deadline = System.nanoTime() + Math.max(200_000_000L, shutdownFlushTimeout.toNanos());
        while ((!queue.isEmpty() || workerBusy.get()) && System.nanoTime() < deadline) {
            if (state.get() == CollectorState.FAILED) {
                break;
            }
            Thread.sleep(5);
        }
    }

    @Override
    public void recordConstructionFailure() {
        metrics.recordAttempted();
        metrics.recordInvalidOrFailed();
    }

    public CollectorHealthMetrics.Snapshot metricsSnapshot() {
        return metrics.snapshot();
    }

    public CollectorState state() {
        return state.get();
    }

    public Optional<String> lastFailureSummary() {
        return Optional.ofNullable(lastFailureSummary.get());
    }

    public long pendingUnpersistedLosses() {
        return pendingUnpersistedDrops.get();
    }

    @Override
    public synchronized void start() {
        if (running.get() || state.get() == CollectorState.FAILED) {
            return;
        }
        accepting.set(true);
        running.set(true);
        state.set(CollectorState.RUNNING);
        lifecycleRunning.set(true);
        lifecycleThread = new Thread(this::runLifecycleLoop, "devscope-lifecycle-dispatcher");
        lifecycleThread.setDaemon(true);
        lifecycleThread.start();
        batcherThread = new Thread(this::runLoop, "devscope-collector-batcher");
        batcherThread.setDaemon(true);
        batcherThread.start();
    }

    @Override
    public synchronized void stop() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        state.compareAndSet(CollectorState.RUNNING, CollectorState.STOPPING);
        accepting.set(false);
        if (batcherThread != null) {
            try {
                batcherThread.join(Math.max(50L, shutdownFlushTimeout.toMillis()));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            if (batcherThread.isAlive()) {
                batcherThread.interrupt();
            }
        }
        lifecycleRunning.set(false);
        if (lifecycleThread != null) {
            lifecycleThread.interrupt();
            try {
                lifecycleThread.join(Math.max(50L, shutdownFlushTimeout.toMillis()));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        int undrained = drainRemainingQueue();
        if (undrained > 0) {
            metrics.recordDroppedOnShutdown(undrained);
            pendingUnpersistedDrops.addAndGet(undrained);
        }
        state.compareAndSet(CollectorState.STOPPING, CollectorState.STOPPED);
    }

    @Override
    public void stop(Runnable callback) {
        stop();
        callback.run();
    }

    @Override
    public boolean isRunning() {
        return running.get();
    }

    private void runLoop() {
        List<EvidenceEvent> batch = new ArrayList<>(maxBatchSize);
        long pollMillis = Math.max(5L, Math.min(50L, flushInterval.toMillis()));
        try {
            while (accepting.get() || !queue.isEmpty() || !workflowQueue.isEmpty()) {
                WorkflowSubmission workflow = workflowQueue.poll();
                if (workflow != null) {
                    workerBusy.set(true);
                    try {
                        flushWorkflow(workflow);
                    } finally {
                        workerBusy.set(false);
                    }
                    continue;
                }
                EvidenceEvent first;
                try {
                    first = queue.poll(pollMillis, TimeUnit.MILLISECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
                if (first == null) {
                    continue;
                }
                workerBusy.set(true);
                try {
                    batch.clear();
                    batch.add(first);
                    queue.drainTo(batch, maxBatchSize - 1);
                    flushBatch(batch);
                    batch.clear();
                } finally {
                    workerBusy.set(false);
                }
            }
        } catch (RuntimeException ex) {
            handleUnexpectedFailure(ex, batch);
        }
    }

    private void handleUnexpectedFailure(RuntimeException ex, List<EvidenceEvent> inFlightBatch) {
        accepting.set(false);
        running.set(false);
        state.set(CollectorState.FAILED);
        String summary = ex.getClass().getName()
            + (ex.getMessage() != null ? ": " + ex.getMessage() : "");
        lastFailureSummary.set(summary);
        metrics.recordCollectorThreadFailure();

        long failedCount = inFlightBatch.size() + drainRemainingQueue();
        for (EvidenceEvent event : inFlightBatch) {
            CompletableFuture<BundleAdmissionReceipt> receipt = admissionReceipts.remove(event.eventId());
            if (receipt != null) {
                receipt.complete(BundleAdmissionReceipt.failed());
            }
        }
        if (failedCount > 0) {
            metrics.recordInvalidOrFailed(failedCount);
            pendingUnpersistedDrops.addAndGet(failedCount);
        }
    }

    private int drainRemainingQueue() {
        int count = 0;
        EvidenceEvent event;
        while ((event = queue.poll()) != null) {
            count++;
            CompletableFuture<BundleAdmissionReceipt> receipt = admissionReceipts.remove(event.eventId());
            if (receipt != null) {
                receipt.complete(BundleAdmissionReceipt.dropped());
            }
        }
        WorkflowSubmission workflow;
        while ((workflow = workflowQueue.poll()) != null) {
            int workflowEvents = workflow.events().size();
            metrics.recordDroppedOnShutdown(workflowEvents);
            pendingUnpersistedDrops.addAndGet(workflowEvents);
        }
        return count;
    }

    private void flushWorkflow(WorkflowSubmission submission) {
        List<EvidenceEvent> valid = new ArrayList<>(submission.events().size());
        try {
            for (EvidenceEvent event : submission.events()) {
                validator.validateEvent(event);
                valid.add(event);
            }
        } catch (RuntimeException ex) {
            metrics.recordInvalidOrFailed(submission.events().size());
            submission.callback().accept(BundleLifecycleEvent.failed(
                idGenerator.newEventId(), ex));
            return;
        }

        boolean complete = valid.stream().allMatch(event ->
            event.eventCompleteness() == io.devscope.api.evidence.CompletenessStatus.COMPLETE);
        EvidenceCompleteness completeness = EvidenceCompleteness.builder()
            .stateSnapshotComplete(complete)
            .missingSources(complete ? Set.of() : Set.of("workflow-evidence"))
            .build();
        EvidenceBundle bundle = new EvidenceBundle(
            "1", idGenerator.newEventId(), clock.now(), valid, completeness);
        metrics.recordBatchSubmitted();
        try {
            LocalEvidenceStore.EnqueueResult result = store.submitBundle(bundle, event -> {
                publishBundleLifecycle(event);
                submission.callback().accept(event);
            });
            if (result == LocalEvidenceStore.EnqueueResult.REJECTED_QUEUE_FULL) {
                metrics.recordStorageRejectedQueueFull(valid.size());
            } else if (result == LocalEvidenceStore.EnqueueResult.REJECTED_SHUTTING_DOWN) {
                metrics.recordStorageRejectedShuttingDown(valid.size());
            }
        } catch (RuntimeException ex) {
            metrics.recordStorageSubmitFailed(valid.size());
            submission.callback().accept(BundleLifecycleEvent.failed(bundle.bundleId(), ex));
        }
    }

    private void flushBatch(List<EvidenceEvent> batch) {
        List<EvidenceEvent> valid = new ArrayList<>(batch.size());
        for (EvidenceEvent event : batch) {
            try {
                validator.validateEvent(event);
                valid.add(event);
            } catch (RuntimeException ex) {
                metrics.recordInvalidOrFailed();
                CompletableFuture<BundleAdmissionReceipt> receipt = admissionReceipts.remove(event.eventId());
                if (receipt != null) {
                    receipt.complete(BundleAdmissionReceipt.failed());
                }
            }
        }
        if (valid.isEmpty()) {
            return;
        }

        // Compute new collector-side drops since last flush (excluding storage rejections already accounted)
        CollectorHealthMetrics.Snapshot m = metrics.snapshot();
        long collectorSideDropsNow = m.collectorDroppedQueueFull()
            + m.collectorDroppedShuttingDown()
            + m.collectorInvalidOrFailed()
            + m.collectorDroppedOnShutdown();
        long prevDrops = lastAccountedCollectorDrops.getAndSet(collectorSideDropsNow);
        long newCollectorDrops = Math.max(0L, collectorSideDropsNow - prevDrops);

        long overflowsNow = m.collectorDroppedQueueFull();
        long prevOverflows = lastAccountedQueueOverflows.getAndSet(overflowsNow);
        long newCollectorOverflows = Math.max(0L, overflowsNow - prevOverflows);

        long totalDropsForBundle = pendingUnpersistedDrops.get() + newCollectorDrops;
        long totalOverflowsForBundle = pendingUnpersistedOverflows.get() + newCollectorOverflows;

        Set<String> missingSourcesForBundle = new TreeSet<>(pendingMissingSources);
        if (newCollectorOverflows > 0) {
            missingSourcesForBundle.add("collector-queue-overflow");
        }
        if (newCollectorDrops > newCollectorOverflows) {
            missingSourcesForBundle.add("collector-drop");
        }

        EvidenceCompleteness completeness = EvidenceCompleteness.builder()
            .missingSources(missingSourcesForBundle)
            .droppedEventCount(totalDropsForBundle)
            .queueOverflowCount(totalOverflowsForBundle)
            .stateSnapshotComplete(totalDropsForBundle == 0 && totalOverflowsForBundle == 0)
            .build();

        EvidenceBundle bundle = new EvidenceBundle(
            "1",
            idGenerator.newEventId(),
            clock.now(),
            valid,
            completeness
        );

        List<CompletableFuture<BundleAdmissionReceipt>> receipts = valid.stream()
            .map(EvidenceEvent::eventId)
            .map(admissionReceipts::get)
            .filter(Objects::nonNull)
            .toList();
        if (!receipts.isEmpty()) {
            bundleReceipts.put(bundle.bundleId(), receipts);
        }

        metrics.recordBatchSubmitted();
        LocalEvidenceStore.EnqueueResult enqueueResult;
        try {
            enqueueResult = store.submitBundle(bundle, this::publishBundleLifecycle);
        } catch (RuntimeException ex) {
            metrics.recordStorageSubmitFailed(valid.size());
            pendingUnpersistedDrops.set(totalDropsForBundle + valid.size());
            pendingUnpersistedOverflows.set(totalOverflowsForBundle);
            pendingMissingSources.addAll(missingSourcesForBundle);
            pendingMissingSources.add("storage-submit-failure");
            publishBundleLifecycle(BundleLifecycleEvent.failed(bundle.bundleId(), ex));
            return;
        }

        switch (enqueueResult) {
            case ACCEPTED_IN_QUEUE -> {
                pendingUnpersistedDrops.set(0L);
                pendingUnpersistedOverflows.set(0L);
                pendingMissingSources.clear();
            }
            case REJECTED_QUEUE_FULL -> {
                metrics.recordStorageRejectedQueueFull(valid.size());
                pendingUnpersistedDrops.set(totalDropsForBundle + valid.size());
                pendingUnpersistedOverflows.set(totalOverflowsForBundle + valid.size());
                pendingMissingSources.addAll(missingSourcesForBundle);
                pendingMissingSources.add("storage-queue-full");
            }
            case REJECTED_SHUTTING_DOWN -> {
                metrics.recordStorageRejectedShuttingDown(valid.size());
                pendingUnpersistedDrops.set(totalDropsForBundle + valid.size());
                pendingUnpersistedOverflows.set(totalOverflowsForBundle);
                pendingMissingSources.addAll(missingSourcesForBundle);
                pendingMissingSources.add("storage-shutting-down");
            }
        }
    }

    private void publishBundleLifecycle(BundleLifecycleEvent event) {
        List<CompletableFuture<BundleAdmissionReceipt>> receipts = bundleReceipts.get(event.bundleId());
        if (receipts != null) {
            if (event.phase() == BundleLifecycleEvent.Phase.ACCEPTED) {
                receipts.forEach(receipt -> receipt.complete(BundleAdmissionReceipt.accepted(event.bundleId())));
                bundleReceipts.remove(event.bundleId());
            } else if (event.phase() == BundleLifecycleEvent.Phase.FAILED
                || event.phase() == BundleLifecycleEvent.Phase.DROPPED) {
                receipts.forEach(receipt -> receipt.complete(event.phase() == BundleLifecycleEvent.Phase.DROPPED
                    ? BundleAdmissionReceipt.dropped() : BundleAdmissionReceipt.failed()));
                bundleReceipts.remove(event.bundleId());
            }
        }
        if (!lifecycleQueue.offer(event)) {
            metrics.recordLifecycleNotificationOverflow();
            return;
        }
    }

    private void runLifecycleLoop() {
        while (lifecycleRunning.get() || !lifecycleQueue.isEmpty()) {
            try {
                BundleLifecycleEvent event = lifecycleQueue.poll(50, TimeUnit.MILLISECONDS);
                if (event == null) {
                    continue;
                }
                for (BundleLifecycleListener listener : lifecycleListeners) {
                    try {
                        listener.onBundleLifecycle(event);
                    } catch (RuntimeException ignored) {
                        // Observers are isolated from capture and persistence.
                    }
                }
            } catch (InterruptedException e) {
                if (!lifecycleRunning.get()) {
                    break;
                }
            }
        }
        lifecycleQueue.clear();
    }
}
