import io.devscope.api.evidence.EventType;
import io.devscope.storage.index.EventIndexEntry;
import io.devscope.storage.index.LocalMetadataIndex;

import java.time.Instant;
import java.util.Optional;

public final class LocalMetadataIndexThroughputBench {
    public static void main(String[] args) {
        int entries = args.length == 0 ? 100_000 : Integer.parseInt(args[0]);
        LocalMetadataIndex index = new LocalMetadataIndex();
        long appendStart = System.nanoTime();
        for (int i = 0; i < entries; i++) index.indexEvent(entry(i));
        long appendNanos = System.nanoTime() - appendStart;
        long publishStart = System.nanoTime();
        index.publishSnapshot();
        long publishNanos = System.nanoTime() - publishStart;

        LocalMetadataIndex.IndexSnapshot snapshot = index.snapshot();
        long queryStart = System.nanoTime();
        long checksum = 0;
        for (int i = 0; i < 2_000; i++) {
            int n = i % entries;
            checksum += snapshot.rowsForBundleId("bundle-" + n).length;
            checksum += snapshot.rowsForTraceId("trace-" + n).length;
            checksum += snapshot.rowsForTransactionId("tx-" + n).length;
            checksum += snapshot.rowsForCorrelationId("corr-" + n).length;
            checksum += snapshot.rowsForEntityId("entity-" + n).length;
            checksum += snapshot.rowForEventId("event-" + n) == null ? 0 : 1;
        }
        long queryNanos = System.nanoTime() - queryStart;
        System.out.printf("entries=%d appendMs=%.3f publishMs=%.3f queryAvgUs=%.3f checksum=%d%n",
            entries, appendNanos / 1_000_000.0, publishNanos / 1_000_000.0,
            queryNanos / 2_000.0, checksum);
    }

    private static EventIndexEntry entry(int i) {
        return new EventIndexEntry("event-" + i, "bundle-" + i, i / 100L, i * 64L, i,
            Instant.ofEpochMilli(i), EventType.SERVICE_OPERATION, "service-a",
            Optional.of("trace-" + i), Optional.of("tx-" + i), Optional.of("corr-" + i),
            Optional.of("order"), Optional.of("entity-" + i));
    }
}
