import io.devscope.api.evidence.EventType;
import io.devscope.storage.index.EventIndexEntry;
import io.devscope.storage.index.LocalMetadataIndex;

import java.time.Instant;
import java.lang.ref.Reference;
import java.util.List;
import java.util.Optional;

/**
 * Fork-friendly retained-heap harness for LocalMetadataIndex.
 * The benchmark intentionally uses production APIs only; reflection is not used.
 */
public final class LocalMetadataIndexMemoryBench {
    private static final int GC_ROUNDS = 6;
    private static final Instant BASE = Instant.parse("2026-12-10T00:00:00Z");

    public static void main(String[] args) throws Exception {
        if (args.length != 3) {
            throw new IllegalArgumentException("usage: <entries> <shape> <rep>");
        }
        int entries = Integer.parseInt(args[0]);
        String shape = args[1];
        int repetition = "heapdump".equals(args[2]) ? -1 : Integer.parseInt(args[2]);
        if (entries < 0 || !List.of("full", "duplicate", "minimal").contains(shape)) {
            throw new IllegalArgumentException("invalid entries or shape");
        }

        // Warm the class graph before baseline measurement.
        LocalMetadataIndex index = new LocalMetadataIndex();
        index.snapshot();
        forceGc();
        long emptyUsed = usedHeap();

        for (int i = 0; i < entries; i++) {
            index.indexEvent(entry(i, shape));
        }
        forceGc();
        long preSnapshotUsed = usedHeap();
        long preSnapshotDelta = preSnapshotUsed - emptyUsed;

        index.publishSnapshot();
        forceGc();
        long publishedUsed = usedHeap();
        long publishedDelta = publishedUsed - emptyUsed;

        LocalMetadataIndex.IndexSnapshot snapshot = index.snapshot();
        long entryReferences = snapshot.orderedEntries().size();
        long eventIdKeys = snapshot.byEventId().size();
        long bundleKeys = snapshot.byBundleId().size();
        long traceKeys = snapshot.byTraceId().size();
        long transactionKeys = snapshot.byTransactionId().size();
        long correlationKeys = snapshot.byCorrelationId().size();
        long entityKeys = snapshot.byEntityId().size();

        System.out.printf(
            "RESULT entries=%d shape=%s rep=%d emptyUsed=%d preSnapshotUsed=%d publishedUsed=%d "
                + "preSnapshotDelta=%d publishedDelta=%d preBytesPerEntry=%.3f publishedBytesPerEntry=%.3f "
                + "entryRefs=%d eventIdKeys=%d bundleKeys=%d traceKeys=%d transactionKeys=%d correlationKeys=%d entityKeys=%d%n",
            entries, shape, repetition, emptyUsed, preSnapshotUsed, publishedUsed,
            preSnapshotDelta, publishedDelta,
            entries == 0 ? 0.0 : (double) preSnapshotDelta / entries,
            entries == 0 ? 0.0 : (double) publishedDelta / entries,
            entryReferences, eventIdKeys, bundleKeys, traceKeys, transactionKeys, correlationKeys, entityKeys
        );
        if (repetition == -1) {
            Reference.reachabilityFence(index);
            Thread.sleep(30_000L);
            Reference.reachabilityFence(index);
        }
    }

    private static EventIndexEntry entry(int i, String shape) {
        boolean full = "full".equals(shape) || "duplicate".equals(shape);
        boolean duplicate = "duplicate".equals(shape);
        String eventId = "event-" + i;
        String bundle = duplicate ? "bundle-shared" : "bundle-" + i;
        Optional<String> trace = full ? Optional.of(duplicate ? "trace-shared" : "trace-" + i) : Optional.empty();
        Optional<String> transaction = full ? Optional.of(duplicate ? "tx-shared" : "tx-" + i) : Optional.empty();
        Optional<String> correlation = full ? Optional.of(duplicate ? "corr-shared" : "corr-" + i) : Optional.empty();
        Optional<String> entityType = full ? Optional.of("order") : Optional.empty();
        Optional<String> entity = full ? Optional.of(duplicate ? "entity-shared" : "entity-" + i) : Optional.empty();
        return new EventIndexEntry(
            eventId, bundle, i / 100L, i * 64L, i,
            BASE.plusNanos(i), EventType.SERVICE_OPERATION, "service-a",
            trace, transaction, correlation, entityType, entity
        );
    }

    private static long usedHeap() {
        Runtime runtime = Runtime.getRuntime();
        return runtime.totalMemory() - runtime.freeMemory();
    }

    private static void forceGc() throws InterruptedException {
        long previous = Long.MAX_VALUE;
        for (int i = 0; i < GC_ROUNDS; i++) {
            System.gc();
            Thread.sleep(100L);
            long current = usedHeap();
            if (Math.abs(previous - current) < 1024L) {
                break;
            }
            previous = current;
        }
    }
}
