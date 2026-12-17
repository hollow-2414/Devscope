import io.devscope.api.evidence.EventType;
import io.devscope.storage.index.EventIndexEntry;
import io.devscope.storage.index.LocalMetadataIndex;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public final class LocalMetadataIndexThroughputCompareBench {
    public static void main(String[] args) {
        String mode = args.length == 0 ? "compact" : args[0];
        int entries = args.length < 2 ? 100_000 : Integer.parseInt(args[1]);
        long appendStart = System.nanoTime();
        if (mode.equals("compact")) {
            LocalMetadataIndex index = new LocalMetadataIndex();
            for (int i = 0; i < entries; i++) index.indexEvent(entry(i));
            long appendNanos = System.nanoTime() - appendStart;
            long publishStart = System.nanoTime(); index.publishSnapshot(); long publishNanos = System.nanoTime() - publishStart;
            LocalMetadataIndex.IndexSnapshot snap = index.snapshot();
            long queryNanos = queryCompact(snap, entries);
            print(mode, entries, appendNanos, publishNanos, queryNanos);
        } else if (mode.equals("original")) {
            OriginalIndex index = new OriginalIndex();
            for (int i = 0; i < entries; i++) index.indexEvent(entry(i));
            long appendNanos = System.nanoTime() - appendStart;
            long publishStart = System.nanoTime(); index.publishSnapshot(); long publishNanos = System.nanoTime() - publishStart;
            long queryNanos = queryOriginal(index, entries);
            print(mode, entries, appendNanos, publishNanos, queryNanos);
        } else throw new IllegalArgumentException("mode must be compact or original");
    }

    private static long queryCompact(LocalMetadataIndex.IndexSnapshot s, int entries) {
        long start = System.nanoTime(), checksum = 0;
        for (int i = 0; i < 2_000; i++) { int n = i % entries; checksum += s.rowsForBundleId("bundle-" + n).length; checksum += s.rowsForTraceId("trace-" + n).length; checksum += s.rowsForTransactionId("tx-" + n).length; checksum += s.rowsForCorrelationId("corr-" + n).length; checksum += s.rowsForEntityId("entity-" + n).length; checksum += s.rowForEventId("event-" + n) == null ? 0 : 1; }
        System.out.print(" checksum=" + checksum); return System.nanoTime() - start;
    }

    private static long queryOriginal(OriginalIndex s, int entries) {
        long start = System.nanoTime(), checksum = 0;
        for (int i = 0; i < 2_000; i++) { int n = i % entries; checksum += s.bundle("bundle-" + n).size(); checksum += s.trace("trace-" + n).size(); checksum += s.tx("tx-" + n).size(); checksum += s.corr("corr-" + n).size(); checksum += s.entity("entity-" + n).size(); checksum += s.event("event-" + n) == null ? 0 : 1; }
        System.out.print(" checksum=" + checksum); return System.nanoTime() - start;
    }

    private static void print(String mode, int entries, long append, long publish, long query) {
        System.out.printf("mode=%s entries=%d appendMs=%.3f publishMs=%.3f queryAvgUs=%.3f%n", mode, entries, append / 1_000_000.0, publish / 1_000_000.0, query / 2_000.0);
    }

    private static EventIndexEntry entry(int i) {
        return new EventIndexEntry("event-" + i, "bundle-" + i, i / 100L, i * 64L, i, Instant.ofEpochMilli(i), EventType.SERVICE_OPERATION, "service-a", Optional.of("trace-" + i), Optional.of("tx-" + i), Optional.of("corr-" + i), Optional.of("order"), Optional.of("entity-" + i));
    }

    private static final class OriginalIndex {
        private final Map<String, EventIndexEntry> event = new LinkedHashMap<>();
        private final Map<String, List<EventIndexEntry>> bundle = new HashMap<>(), trace = new HashMap<>(), tx = new HashMap<>(), corr = new HashMap<>(), entity = new HashMap<>();
        private Map<String, EventIndexEntry> eventSnapshot = Map.of();
        private Map<String, List<EventIndexEntry>> bundleSnapshot = Map.of(), traceSnapshot = Map.of(), txSnapshot = Map.of(), corrSnapshot = Map.of(), entitySnapshot = Map.of();
        void indexEvent(EventIndexEntry e) { if (event.putIfAbsent(e.eventId(), e) != null) return; bundle.computeIfAbsent(e.bundleId(), k -> new ArrayList<>()).add(e); e.traceId().ifPresent(k -> trace.computeIfAbsent(k, x -> new ArrayList<>()).add(e)); e.transactionId().ifPresent(k -> tx.computeIfAbsent(k, x -> new ArrayList<>()).add(e)); e.correlationId().ifPresent(k -> corr.computeIfAbsent(k, x -> new ArrayList<>()).add(e)); e.entityId().ifPresent(k -> entity.computeIfAbsent(k, x -> new ArrayList<>()).add(e)); }
        void publishSnapshot() { eventSnapshot = Map.copyOf(event); bundleSnapshot = freeze(bundle); traceSnapshot = freeze(trace); txSnapshot = freeze(tx); corrSnapshot = freeze(corr); entitySnapshot = freeze(entity); }
        EventIndexEntry event(String k) { return eventSnapshot.get(k); } List<EventIndexEntry> bundle(String k) { return bundleSnapshot.getOrDefault(k, List.of()); } List<EventIndexEntry> trace(String k) { return traceSnapshot.getOrDefault(k, List.of()); } List<EventIndexEntry> tx(String k) { return txSnapshot.getOrDefault(k, List.of()); } List<EventIndexEntry> corr(String k) { return corrSnapshot.getOrDefault(k, List.of()); } List<EventIndexEntry> entity(String k) { return entitySnapshot.getOrDefault(k, List.of()); }
        private static Map<String, List<EventIndexEntry>> freeze(Map<String, List<EventIndexEntry>> source) { Map<String, List<EventIndexEntry>> out = new HashMap<>(); source.forEach((k, v) -> out.put(k, Collections.unmodifiableList(new ArrayList<>(v)))); return Map.copyOf(out); }
    }
}
