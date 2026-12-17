package io.devscope.storage.index;

import io.devscope.api.evidence.EventType;
import io.devscope.evidence.model.EvidenceBundle;
import io.devscope.storage.config.DuplicateEventPolicy;
import io.devscope.storage.segment.RecordPayloadCodec;
import io.devscope.storage.segment.SegmentFormat;
import io.devscope.storage.segment.SegmentReader;
import io.devscope.storage.segment.SegmentRecovery;

import java.time.Instant;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Compact, rebuildable metadata index using chunked columnar rows and integer postings. */
public final class LocalMetadataIndex {
    private static final int CHUNK_SIZE = 1024;

    private final RowStore rows = new RowStore();
    private final Map<String, Integer> byEventId = new LinkedHashMap<>();
    private final Map<String, Posting> byBundleId = new HashMap<>();
    private final Map<String, Posting> byTraceId = new HashMap<>();
    private final Map<String, Posting> byTransactionId = new HashMap<>();
    private final Map<String, Posting> byCorrelationId = new HashMap<>();
    private final Map<String, Posting> byEntityId = new HashMap<>();
    private final Map<String, BundleLocation> bundleMetas = new HashMap<>();
    private final BitSet removedRows = new BitSet();
    private long snapshotVersion;
    private volatile IndexSnapshot snapshot = IndexSnapshot.empty(0L);

    public synchronized DuplicateCheckResult checkDuplicate(String eventId, int crc, DuplicateEventPolicy policy) {
        Integer rowId = byEventId.get(eventId);
        if (rowId == null) return DuplicateCheckResult.NEW;
        if (rows.payloadCrc32c(rowId) != crc) return DuplicateCheckResult.CONFLICTING_PAYLOAD;
        return policy == DuplicateEventPolicy.REJECT_DUPLICATE
            ? DuplicateCheckResult.DUPLICATE_REJECTED : DuplicateCheckResult.DUPLICATE_IGNORED;
    }

    public synchronized void indexEvent(EventIndexEntry entry) {
        Objects.requireNonNull(entry, "entry must not be null");
        if (byEventId.containsKey(entry.eventId())) return;
        int rowId = rows.append(entry);
        byEventId.put(entry.eventId(), rowId);
        byBundleId.put(entry.bundleId(), append(byBundleId.get(entry.bundleId()), rowId));
        entry.traceId().ifPresent(id -> byTraceId.put(id, append(byTraceId.get(id), rowId)));
        entry.transactionId().ifPresent(id -> byTransactionId.put(id, append(byTransactionId.get(id), rowId)));
        entry.correlationId().ifPresent(id -> byCorrelationId.put(id, append(byCorrelationId.get(id), rowId)));
        entry.entityId().ifPresent(id -> byEntityId.put(id, append(byEntityId.get(id), rowId)));
    }

    public synchronized void indexBundleMeta(String bundleId, long segmentId, long offset, Instant createdAt) {
        bundleMetas.put(bundleId, new BundleLocation(bundleId, segmentId, offset, createdAt));
    }

    public synchronized void removeSegment(long segmentId) {
        for (int rowId = 0; rowId < rows.size(); rowId++) {
            if (!removedRows.get(rowId) && rows.segmentId(rowId) == segmentId) removedRows.set(rowId);
        }
        compactRemovedRows();
        bundleMetas.values().removeIf(meta -> meta.segmentId() == segmentId);
        publishSnapshot();
    }

    public synchronized void publishSnapshot() {
        snapshotVersion++;
        snapshot = new IndexSnapshot(rows.snapshot(), Map.copyOf(byEventId), freeze(byBundleId),
            freeze(byTraceId), freeze(byTransactionId), freeze(byCorrelationId),
            freeze(byEntityId), Map.copyOf(bundleMetas), (BitSet) removedRows.clone(), snapshotVersion);
    }

    public synchronized void rebuildFromRecoveredSegments(List<SegmentRecovery.RecoveredSegment> segments, RecordPayloadCodec codec) {
        rows.clear(); byEventId.clear(); byBundleId.clear(); byTraceId.clear(); byTransactionId.clear();
        byCorrelationId.clear(); byEntityId.clear(); bundleMetas.clear(); removedRows.clear();
        for (SegmentRecovery.RecoveredSegment seg : segments) {
            for (SegmentReader.RawSegmentRecord raw : seg.records()) {
                if (raw.recordType() == SegmentFormat.RECORD_TYPE_EVENT) {
                    RecordPayloadCodec.StoredEventRecord decoded = codec.decodeEvent(raw.payload());
                    indexEvent(EventIndexEntry.from(decoded.bundleId(), seg.header().segmentId(), raw.offset(),
                        SegmentFormat.crc32c(raw.payload()), decoded.event()));
                } else if (raw.recordType() == SegmentFormat.RECORD_TYPE_BUNDLE_META) {
                    EvidenceBundle meta = codec.decodeBundleMeta(raw.payload());
                    indexBundleMeta(meta.bundleId(), seg.header().segmentId(), raw.offset(), meta.createdAt());
                }
            }
        }
        publishSnapshot();
    }

    public IndexSnapshot snapshot() { return snapshot; }

    private void compactRemovedRows() {
        if (removedRows.isEmpty()) return;
        RowStore compacted = new RowStore();
        Map<String, Integer> eventMap = new LinkedHashMap<>();
        Map<String, Posting> bundleMap = new HashMap<>(), traceMap = new HashMap<>(), txMap = new HashMap<>(), corrMap = new HashMap<>(), entityMap = new HashMap<>();
        for (int oldId = 0; oldId < rows.size(); oldId++) {
            if (removedRows.get(oldId)) continue;
            EventIndexEntry entry = rows.entry(oldId);
            int newId = compacted.append(entry);
            eventMap.put(entry.eventId(), newId);
            bundleMap.put(entry.bundleId(), append(bundleMap.get(entry.bundleId()), newId));
            entry.traceId().ifPresent(id -> traceMap.put(id, append(traceMap.get(id), newId)));
            entry.transactionId().ifPresent(id -> txMap.put(id, append(txMap.get(id), newId)));
            entry.correlationId().ifPresent(id -> corrMap.put(id, append(corrMap.get(id), newId)));
            entry.entityId().ifPresent(id -> entityMap.put(id, append(entityMap.get(id), newId)));
        }
        rows.replaceWith(compacted); byEventId.clear(); byEventId.putAll(eventMap);
        replace(byBundleId, bundleMap); replace(byTraceId, traceMap); replace(byTransactionId, txMap);
        replace(byCorrelationId, corrMap); replace(byEntityId, entityMap); removedRows.clear();
    }

    private static void replace(Map<String, Posting> target, Map<String, Posting> source) { target.clear(); target.putAll(source); }
    private static Posting append(Posting posting, int rowId) { return posting == null ? Posting.single(rowId) : posting.append(rowId); }
    private static Map<String, Posting> freeze(Map<String, Posting> source) {
        Map<String, Posting> result = new HashMap<>(source.size());
        source.forEach((key, value) -> result.put(key, value.copy()));
        return Map.copyOf(result);
    }

    public enum DuplicateCheckResult { NEW, DUPLICATE_IGNORED, DUPLICATE_REJECTED, CONFLICTING_PAYLOAD }
    public record BundleLocation(String bundleId, long segmentId, long offset, Instant createdAt) { }

    /** Compatibility view; row-based methods avoid materializing EventIndexEntry collections. */
    public static final class IndexSnapshot {
        private final RowSnapshot rows;
        private final Map<String, Integer> byEventId;
        private final Map<String, Posting> byBundleId, byTraceId, byTransactionId, byCorrelationId, byEntityId;
        private final Map<String, BundleLocation> bundleMetas;
        private final BitSet removedRows;
        private final long version;

        private IndexSnapshot(RowSnapshot rows, Map<String, Integer> event, Map<String, Posting> bundle,
            Map<String, Posting> trace, Map<String, Posting> tx, Map<String, Posting> corr,
            Map<String, Posting> entity, Map<String, BundleLocation> metas, BitSet removed, long version) {
            this.rows = rows; byEventId = event; byBundleId = bundle; byTraceId = trace; byTransactionId = tx;
            byCorrelationId = corr; byEntityId = entity; bundleMetas = metas; removedRows = removed; this.version = version;
        }

        private static IndexSnapshot empty(long version) { return new IndexSnapshot(RowSnapshot.empty(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), new BitSet(), version); }
        public long version() { return version; }
        public Optional<EventIndexEntry> findByEventId(String id) { Integer r = byEventId.get(id); return r == null || !isLive(r) ? Optional.empty() : Optional.of(entry(r)); }
        public Optional<BundleLocation> findBundleMeta(String id) { return Optional.ofNullable(bundleMetas.get(id)); }
        public Map<String, BundleLocation> bundleMetas() { return bundleMetas; }

        public int[] orderedRowIds() {
            int[] result = new int[rows.size() - removedRows.cardinality()]; int n = 0;
            for (int i = 0; i < rows.size(); i++) if (isLive(i)) result[n++] = i;
            return result;
        }
        public int lastOrderedRowId() {
            for (int rowId = rows.size() - 1; rowId >= 0; rowId--) {
                if (isLive(rowId)) return rowId;
            }
            return -1;
        }
        public int[] rowsForBundleId(String key) { return liveRows(byBundleId.get(key)); }
        public int[] rowsForTraceId(String key) { return liveRows(byTraceId.get(key)); }
        public int[] rowsForTransactionId(String key) { return liveRows(byTransactionId.get(key)); }
        public int[] rowsForCorrelationId(String key) { return liveRows(byCorrelationId.get(key)); }
        public int[] rowsForEntityId(String key) { return liveRows(byEntityId.get(key)); }
        public Integer rowForEventId(String key) { Integer r = byEventId.get(key); return r != null && isLive(r) ? r : null; }
        public boolean isLive(int rowId) { return !removedRows.get(rowId); }
        public EventIndexEntry entry(int rowId) { return rows.entry(rowId); }
        public String eventId(int rowId) { return rows.eventId(rowId); } public String bundleId(int rowId) { return rows.bundleId(rowId); }
        public String traceId(int rowId) { return rows.traceId(rowId); } public String transactionId(int rowId) { return rows.transactionId(rowId); }
        public String correlationId(int rowId) { return rows.correlationId(rowId); } public String entityType(int rowId) { return rows.entityType(rowId); }
        public String entityId(int rowId) { return rows.entityId(rowId); } public long segmentId(int rowId) { return rows.segmentId(rowId); }
        public long offset(int rowId) { return rows.offset(rowId); } public Instant observedAt(int rowId) { return rows.observedAt(rowId); }
        public EventType eventType(int rowId) { return rows.eventType(rowId); } public String serviceName(int rowId) { return rows.serviceName(rowId); }

        // Compatibility materializations for existing callers and benchmark harnesses.
        public List<EventIndexEntry> orderedEntries() { List<EventIndexEntry> out = new ArrayList<>(); for (int r : orderedRowIds()) out.add(entry(r)); return List.copyOf(out); }
        public Map<String, EventIndexEntry> byEventId() { Map<String, EventIndexEntry> out = new LinkedHashMap<>(); byEventId.forEach((k, r) -> { if (isLive(r)) out.put(k, entry(r)); }); return Map.copyOf(out); }
        public Map<String, List<EventIndexEntry>> byBundleId() { return materialize(byBundleId); }
        public Map<String, List<EventIndexEntry>> byTraceId() { return materialize(byTraceId); }
        public Map<String, List<EventIndexEntry>> byTransactionId() { return materialize(byTransactionId); }
        public Map<String, List<EventIndexEntry>> byCorrelationId() { return materialize(byCorrelationId); }
        public Map<String, List<EventIndexEntry>> byEntityId() { return materialize(byEntityId); }

        private int[] liveRows(Posting posting) { if (posting == null) return new int[0]; int n = 0; for (int i = 0; i < posting.size; i++) if (isLive(posting.rows[i])) n++; int[] out = new int[n]; n = 0; for (int i = 0; i < posting.size; i++) if (isLive(posting.rows[i])) out[n++] = posting.rows[i]; return out; }
        private Map<String, List<EventIndexEntry>> materialize(Map<String, Posting> source) {
            Map<String, List<EventIndexEntry>> out = new HashMap<>();
            source.forEach((k, p) -> { List<EventIndexEntry> values = new ArrayList<>(); for (int i = 0; i < p.size; i++) if (isLive(p.rows[i])) values.add(entry(p.rows[i])); if (!values.isEmpty()) out.put(k, List.copyOf(values)); });
            return Map.copyOf(out);
        }
    }

    private static final class Posting {
        private int[] rows;
        private int size;
        private Posting(int[] rows) { this.rows = rows; this.size = rows.length; }
        private static Posting single(int rowId) { return new Posting(new int[] { rowId }); }
        private Posting append(int rowId) {
            if (size == rows.length) {
                int[] next = new int[Math.max(4, rows.length * 2)];
                System.arraycopy(rows, 0, next, 0, size);
                rows = next;
            }
            rows[size++] = rowId;
            return this;
        }
        private Posting copy() { int[] copy = new int[size]; System.arraycopy(rows, 0, copy, 0, size); return new Posting(copy); }
    }

    private static final class RowStore {
        private final List<RowChunk> sealed = new ArrayList<>(); private RowChunk current; private int size;
        private int append(EventIndexEntry entry) { if (current == null || current.count == CHUNK_SIZE) { if (current != null) sealed.add(current); current = new RowChunk(); } int id = size++; current.set(current.count++, entry); return id; }
        private RowSnapshot snapshot() { List<RowChunk> chunks = new ArrayList<>(sealed); if (current != null) chunks.add(current.copy()); return new RowSnapshot(List.copyOf(chunks), size); }
        private void clear() { sealed.clear(); current = null; size = 0; }
        private void replaceWith(RowStore other) { sealed.clear(); sealed.addAll(other.sealed); current = other.current; size = other.size; }
        private int size() { return size; } private RowChunk chunk(int id) { return id / CHUNK_SIZE < sealed.size() ? sealed.get(id / CHUNK_SIZE) : current; }
        private EventIndexEntry entry(int id) { return chunk(id).entry(id % CHUNK_SIZE); } private int payloadCrc32c(int id) { return chunk(id).crc[id % CHUNK_SIZE]; }
        private long segmentId(int id) { return chunk(id).segment[id % CHUNK_SIZE]; } private String eventId(int id) { return chunk(id).event[id % CHUNK_SIZE]; }
        private String bundleId(int id) { return chunk(id).bundle[id % CHUNK_SIZE]; } private String traceId(int id) { return chunk(id).trace[id % CHUNK_SIZE]; }
        private String transactionId(int id) { return chunk(id).transaction[id % CHUNK_SIZE]; } private String correlationId(int id) { return chunk(id).correlation[id % CHUNK_SIZE]; }
        private String entityType(int id) { return chunk(id).entityType[id % CHUNK_SIZE]; } private String entityId(int id) { return chunk(id).entity[id % CHUNK_SIZE]; }
        private long offset(int id) { return chunk(id).offset[id % CHUNK_SIZE]; } private Instant observedAt(int id) { return chunk(id).observed[id % CHUNK_SIZE]; }
        private EventType eventType(int id) { return chunk(id).type[id % CHUNK_SIZE]; } private String serviceName(int id) { return chunk(id).service[id % CHUNK_SIZE]; }
    }

    private static final class RowSnapshot {
        private final List<RowChunk> chunks; private final int size;
        private RowSnapshot(List<RowChunk> chunks, int size) { this.chunks = chunks; this.size = size; }
        private static RowSnapshot empty() { return new RowSnapshot(List.of(), 0); } private int size() { return size; }
        private RowChunk chunk(int id) { return chunks.get(id / CHUNK_SIZE); } private EventIndexEntry entry(int id) { return chunk(id).entry(id % CHUNK_SIZE); }
        private String eventId(int id) { return chunk(id).event[id % CHUNK_SIZE]; } private String bundleId(int id) { return chunk(id).bundle[id % CHUNK_SIZE]; }
        private String traceId(int id) { return chunk(id).trace[id % CHUNK_SIZE]; } private String transactionId(int id) { return chunk(id).transaction[id % CHUNK_SIZE]; }
        private String correlationId(int id) { return chunk(id).correlation[id % CHUNK_SIZE]; } private String entityType(int id) { return chunk(id).entityType[id % CHUNK_SIZE]; }
        private String entityId(int id) { return chunk(id).entity[id % CHUNK_SIZE]; } private long segmentId(int id) { return chunk(id).segment[id % CHUNK_SIZE]; }
        private long offset(int id) { return chunk(id).offset[id % CHUNK_SIZE]; } private Instant observedAt(int id) { return chunk(id).observed[id % CHUNK_SIZE]; }
        private EventType eventType(int id) { return chunk(id).type[id % CHUNK_SIZE]; } private String serviceName(int id) { return chunk(id).service[id % CHUNK_SIZE]; }
    }

    private static final class RowChunk {
        private final String[] event = new String[CHUNK_SIZE], bundle = new String[CHUNK_SIZE], service = new String[CHUNK_SIZE];
        private final String[] trace = new String[CHUNK_SIZE], transaction = new String[CHUNK_SIZE], correlation = new String[CHUNK_SIZE];
        private final String[] entityType = new String[CHUNK_SIZE], entity = new String[CHUNK_SIZE];
        private final long[] segment = new long[CHUNK_SIZE], offset = new long[CHUNK_SIZE]; private final int[] crc = new int[CHUNK_SIZE];
        private final Instant[] observed = new Instant[CHUNK_SIZE]; private final EventType[] type = new EventType[CHUNK_SIZE]; private int count;
        private void set(int i, EventIndexEntry e) { event[i] = e.eventId(); bundle[i] = e.bundleId(); service[i] = e.serviceName(); segment[i] = e.segmentId(); offset[i] = e.offset(); crc[i] = e.payloadCrc32c(); observed[i] = e.observedAt(); type[i] = e.eventType(); trace[i] = e.traceId().orElse(null); transaction[i] = e.transactionId().orElse(null); correlation[i] = e.correlationId().orElse(null); entityType[i] = e.entityType().orElse(null); entity[i] = e.entityId().orElse(null); }
        private RowChunk copy() { RowChunk c = new RowChunk(); c.count = count; copy(event, c.event); copy(bundle, c.bundle); copy(service, c.service); copy(trace, c.trace); copy(transaction, c.transaction); copy(correlation, c.correlation); copy(entityType, c.entityType); copy(entity, c.entity); System.arraycopy(segment, 0, c.segment, 0, count); System.arraycopy(offset, 0, c.offset, 0, count); System.arraycopy(crc, 0, c.crc, 0, count); System.arraycopy(observed, 0, c.observed, 0, count); System.arraycopy(type, 0, c.type, 0, count); return c; }
        private static void copy(Object[] from, Object[] to) { System.arraycopy(from, 0, to, 0, from.length); }
        private EventIndexEntry entry(int i) { return new EventIndexEntry(event[i], bundle[i], segment[i], offset[i], crc[i], observed[i], type[i], service[i], Optional.ofNullable(trace[i]), Optional.ofNullable(transaction[i]), Optional.ofNullable(correlation[i]), Optional.ofNullable(entityType[i]), Optional.ofNullable(entity[i])); }
    }
}
