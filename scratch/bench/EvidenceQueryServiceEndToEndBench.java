import io.devscope.api.evidence.ClockSource;
import io.devscope.api.evidence.EventType;
import io.devscope.api.evidence.EvidenceOrigin;
import io.devscope.api.evidence.OperationKind;
import io.devscope.api.evidence.Outcome;
import io.devscope.evidence.completeness.EvidenceCompleteness;
import io.devscope.evidence.model.AttributeValue;
import io.devscope.evidence.model.EvidenceBundle;
import io.devscope.evidence.model.EvidenceEvent;
import io.devscope.evidence.model.EvidenceProvenance;
import io.devscope.evidence.model.ExecutionContext;
import io.devscope.evidence.model.OperationInfo;
import io.devscope.evidence.model.ServiceIdentity;
import io.devscope.evidence.model.TimestampInfo;
import io.devscope.storage.config.PlatformStoragePathProvider;
import io.devscope.storage.config.SyncMode;
import io.devscope.storage.index.LocalMetadataIndex;
import io.devscope.storage.query.EvidenceQuery;
import io.devscope.storage.query.EvidenceQueryResult;
import io.devscope.storage.query.EvidenceQueryService;
import io.devscope.storage.retention.SegmentPinRegistry;
import io.devscope.storage.retention.StorageHealthMetrics;
import io.devscope.storage.segment.JsonRecordPayloadCodec;
import io.devscope.storage.segment.SegmentFormat;
import io.devscope.storage.segment.SegmentRecovery;
import io.devscope.storage.segment.SegmentWriter;

import java.io.IOException;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import com.sun.management.ThreadMXBean;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;

/** End-to-end query benchmark. It deliberately lives under scratch/bench and has no production dependencies. */
public final class EvidenceQueryServiceEndToEndBench {
    private static final int MAX_PAYLOAD = 1_048_576;
    private static final int QUERY_WARMUPS = 10;
    private static final int QUERY_MEASUREMENTS = 20;
    private static final int PAGE_SIZE = 50;
    private static final int PAGE_COUNT = 5;

    public static void main(String[] args) throws Exception {
        int entries = args.length > 0 ? Integer.parseInt(args[0]) : 10_000;
        String shape = args.length > 1 ? args[1] : "minimal";
        Path base = Files.createTempDirectory("devscope-query-bench-");
        try {
            Harness h = build(entries, shape, base);
            System.gc();
            long retainedBefore = usedHeap();
            Gc before = metrics();
            for (QueryCase q : h.cases) {
                for (int i = 0; i < QUERY_WARMUPS; i++) q.run(h.service);
            }
            List<String> rows = new ArrayList<>();
            for (QueryCase q : h.cases) {
                Sample s = measure(q, h.service);
                rows.add(String.format(Locale.ROOT,
                    "%d,%s,%s,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d",
                    entries, shape, q.name, s.p50, s.p95, s.p99, s.mean,
                    s.allocPerOp, s.gcCollections, s.gcMillis, s.throughput,
                    s.checksum, retainedBefore, usedHeap(), before.collections(),
                    metrics().collections(), before.millis(), metrics().millis(), h.recoveryMillis));
            }
            System.out.println("entries,shape,query,p50_ns,p95_ns,p99_ns,mean_ns,alloc_bytes_per_query,gc_collections,gc_millis,throughput_qps,checksum,heap_before_bytes,heap_after_bytes,gc_collections_before,gc_collections_after,gc_millis_before,gc_millis_after,recovery_ms");
            rows.forEach(System.out::println);
        } finally {
            deleteTree(base);
        }
    }

    private static Harness build(int entries, String shape, Path base) throws Exception {
        PlatformStoragePathProvider paths = new PlatformStoragePathProvider(base);
        paths.ensureDirectories();
        JsonRecordPayloadCodec codec = new JsonRecordPayloadCodec();
        Instant t0 = Instant.parse("2026-01-01T00:00:00Z");
        try (SegmentWriter writer = SegmentWriter.createNew(paths.segmentsDir(), 1L, t0.toEpochMilli(), MAX_PAYLOAD)) {
            EvidenceBundle meta = new EvidenceBundle("1", "bundle-0", t0, List.of(), EvidenceCompleteness.builder().build());
            writer.appendRecord(SegmentFormat.RECORD_TYPE_BUNDLE_META, codec.encodeBundleMeta(meta), t0.toEpochMilli());
            for (int i = 0; i < entries; i++) {
                EvidenceEvent e = event(i, shape, t0.plusMillis(i));
                String bundle = bundle(i, shape);
                writer.appendRecord(SegmentFormat.RECORD_TYPE_EVENT, codec.encodeEvent(bundle, e), e.timing().observedAt().toEpochMilli());
            }
            writer.sync(SyncMode.FSYNC_PER_BATCH);
        }
        long recoveryStart = System.nanoTime();
        SegmentRecovery.RecoveryResult recovered = new SegmentRecovery(MAX_PAYLOAD).recover(paths);
        LocalMetadataIndex index = new LocalMetadataIndex();
        index.rebuildFromRecoveredSegments(recovered.segments(), codec);
        EvidenceQueryService service = new EvidenceQueryService(paths, index, codec,
            new SegmentPinRegistry(), new StorageHealthMetrics(), recovered.warnings(), MAX_PAYLOAD, 10_000);
        return new Harness(service, cases(entries, shape), (System.nanoTime() - recoveryStart) / 1_000_000L);
    }

    private static List<QueryCase> cases(int entries, String shape) {
        int sample = Math.min(entries - 1, Math.max(1, entries / 2));
        String bundle = bundle(sample, shape);
        String trace = value("trace", sample, shape);
        String tx = value("tx", sample, shape);
        String corr = value("corr", sample, shape);
        String entity = value("entity", sample, shape);
        String service = "svc-" + (shape.equals("minimal") ? "0" : sample % 10);
        Instant from = Instant.parse("2026-01-01T00:00:00Z").plusMillis(entries / 4L);
        Instant to = from.plusMillis(entries / 2L);
        return List.of(
            QueryCase.query("all", EvidenceQuery.builder().limit(PAGE_SIZE).build()),
            QueryCase.query("eventId", EvidenceQuery.builder().eventId("event-" + sample).build()),
            QueryCase.query("bundleId", EvidenceQuery.builder().bundleId(bundle).limit(PAGE_SIZE).build()),
            QueryCase.query("traceId", EvidenceQuery.builder().traceId(trace).limit(PAGE_SIZE).build()),
            QueryCase.query("transactionId", EvidenceQuery.builder().transactionId(tx).limit(PAGE_SIZE).build()),
            QueryCase.query("correlationId", EvidenceQuery.builder().correlationId(corr).limit(PAGE_SIZE).build()),
            QueryCase.query("entityType", EvidenceQuery.builder().entityType("workflow").limit(PAGE_SIZE).build()),
            QueryCase.query("entityId", EvidenceQuery.builder().entityId(entity).limit(PAGE_SIZE).build()),
            QueryCase.query("eventType", EvidenceQuery.builder().eventType(EventType.SERVICE_OPERATION).limit(PAGE_SIZE).build()),
            QueryCase.query("serviceName", EvidenceQuery.builder().serviceName(service).limit(PAGE_SIZE).build()),
            QueryCase.query("timeRange", EvidenceQuery.builder().fromObservedAt(from).toObservedAt(to).limit(PAGE_SIZE).build()),
            QueryCase.query("combined", EvidenceQuery.builder().traceId(trace).entityType("workflow").eventType(EventType.SERVICE_OPERATION).serviceName(service).limit(PAGE_SIZE).build()),
            new QueryCase("pagination", new PaginationCase(entries, shape)),
            new QueryCase("bundleReplay", new ReplayCase(bundle))
        );
    }

    private static Sample measure(QueryCase q, EvidenceQueryService service) throws IOException {
        long[] times = new long[QUERY_MEASUREMENTS];
        java.lang.management.ThreadMXBean baseThread = ManagementFactory.getThreadMXBean();
        ThreadMXBean thread = baseThread instanceof ThreadMXBean t ? t : null;
        boolean alloc = thread != null && thread.isThreadAllocatedMemorySupported();
        if (alloc && !thread.isThreadAllocatedMemoryEnabled()) thread.setThreadAllocatedMemoryEnabled(true);
        long allocStart = alloc ? thread.getThreadAllocatedBytes(Thread.currentThread().threadId()) : -1;
        long checksum = 0;
        long start = System.nanoTime();
        for (int i = 0; i < QUERY_MEASUREMENTS; i++) {
            long t = System.nanoTime();
            checksum += q.run(service);
            times[i] = System.nanoTime() - t;
        }
        long elapsed = System.nanoTime() - start;
        long allocBytes = alloc ? thread.getThreadAllocatedBytes(Thread.currentThread().threadId()) - allocStart : -1;
        java.util.Arrays.sort(times);
        Gc after = metrics();
        return new Sample(times[QUERY_MEASUREMENTS / 2], times[Math.min(QUERY_MEASUREMENTS - 1, (int)(QUERY_MEASUREMENTS * .95))], times[Math.min(QUERY_MEASUREMENTS - 1, (int)(QUERY_MEASUREMENTS * .99))], elapsed / QUERY_MEASUREMENTS, alloc ? allocBytes / QUERY_MEASUREMENTS : -1, after.collections(), after.millis(), QUERY_MEASUREMENTS * 1_000_000_000L / elapsed, checksum);
    }

    private static EvidenceEvent event(int i, String shape, Instant ts) {
        boolean full = shape.equals("full-unique") || shape.equals("duplicate");
        var execution = ExecutionContext.builder();
        if (full) {
            execution.traceId(value("trace", i, shape)).transactionId(value("tx", i, shape))
                .correlationId(value("corr", i, shape)).entityType("workflow").entityId(value("entity", i, shape));
        }
        return EvidenceEvent.builder().eventId("event-" + i).eventType(EventType.SERVICE_OPERATION)
            .timing(TimestampInfo.of(ts, ClockSource.SYSTEM)).service(ServiceIdentity.of("svc-" + (shape.equals("minimal") ? 0 : i % 10)))
            .execution(execution.build())
            .operation(new OperationInfo("op", OperationKind.INTERNAL, Outcome.SUCCESS)).attribute("n", AttributeValue.ofInteger(i))
            .provenance(EvidenceProvenance.direct(EvidenceOrigin.EXPLICIT_API, "bench", "1")).build();
    }
    private static String bundle(int i, String shape) { return shape.equals("minimal") ? "bundle-" + i : "bundle-" + (i % 100); }
    private static String value(String p, int i, String shape) {
        int n = shape.equals("minimal") ? i : i % 100;
        return p.equals("trace") ? String.format(Locale.ROOT, "%032x", n + 1) : p + "-" + n;
    }
    private static long usedHeap() { Runtime r = Runtime.getRuntime(); return r.totalMemory() - r.freeMemory(); }
    private static Gc metrics() { long c = 0, m = 0; for (GarbageCollectorMXBean b : ManagementFactory.getGarbageCollectorMXBeans()) { if (b.getCollectionCount() > 0) c += b.getCollectionCount(); if (b.getCollectionTime() > 0) m += b.getCollectionTime(); } return new Gc(c, m); }
    private static void deleteTree(Path p) throws IOException { if (p == null || !Files.exists(p)) return; try (var s = Files.walk(p)) { s.sorted(java.util.Comparator.reverseOrder()).forEach(x -> { try { Files.deleteIfExists(x); } catch (IOException ignored) {} }); } }
    private record Harness(EvidenceQueryService service, List<QueryCase> cases, long recoveryMillis) {}
    private record Gc(long collections, long millis) {}
    private record Sample(long p50, long p95, long p99, long mean, long allocPerOp, long gcCollections, long gcMillis, long throughput, long checksum) {}
    private record QueryCase(String name, Runner runner) { static QueryCase query(String n, EvidenceQuery q) { return new QueryCase(n, s -> s.query(q).events().size()); } long run(EvidenceQueryService s) throws IOException { return runner.run(s); } }
    private interface Runner { long run(EvidenceQueryService s) throws IOException; }
    private record PaginationCase(int entries, String shape) implements Runner { public long run(EvidenceQueryService s) throws IOException { String cursor = null; long n = 0; for (int i = 0; i < PAGE_COUNT; i++) { EvidenceQueryResult r = s.query(EvidenceQuery.builder().limit(PAGE_SIZE).cursor(cursor).build()); n += r.events().size(); if (r.nextCursor().isEmpty()) break; cursor = r.nextCursor().get(); } return n; } }
    private record ReplayCase(String bundle) implements Runner { public long run(EvidenceQueryService s) throws IOException { return s.replayBundle(bundle).map(b -> (long)b.events().size()).orElse(0L); } }
}
