import com.sun.management.ThreadMXBean;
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
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Stage 5C-G3 benchmark process. One invocation measures exactly one size/shape/repetition.
 * Final settings are samples=1000 and repetitions=5; pilot settings are intentionally smaller.
 */
public final class EvidenceQueryServiceEndToEndBenchG3 {
    private static final int MAX_PAYLOAD = 1_048_576;
    private static final int PAGE_SIZE = 50;
    private static final int PAGE_COUNT = 5;
    private static final Instant BASE = Instant.parse("2026-01-01T00:00:00Z");

    public static void main(String[] args) throws Exception {
        selfCheckPercentiles();
        Config cfg = Config.parse(args);
        require(cfg.entries > 0 && List.of("minimal", "duplicate", "full-unique").contains(cfg.shape));
        Files.createDirectories(cfg.output);
        Path base = Files.createTempDirectory("devscope-g3-");
        try {
            Prepared prepared = prepare(cfg, base);
            List<Case> cases = cases(cfg);
            List<String> phaseRows = new ArrayList<>();
            for (Case c : cases) {
                if (!c.applicable) {
                    phaseRows.add(cfg.entries + "," + cfg.shape + "," + cfg.repetition + "," + c.name + ",NOT_APPLICABLE," + emptyFields(14));
                    continue;
                }
                for (int i = 0; i < cfg.warmups; i++) c.run(prepared.service);
                PhaseResult result = measure(c, prepared.service, cfg.samples);
                Path latency = cfg.output.resolve(fileStem(cfg) + "-" + c.name + "-latency-ns.csv");
                Files.writeString(latency, "sample,latency_ns,result_checksum\n" + result.latencyCsv);
                phaseRows.add(cfg.entries + "," + cfg.shape + "," + cfg.repetition + "," + c.name + ",OK," + result.csvFields(cfg.samples, cfg.warmups));
            }
            Path processFile = cfg.output.resolve(fileStem(cfg) + ".csv");
            String header = "entries,shape,repetition,query,status,p50_ns,p95_ns,p99_ns,mean_ns,min_ns,max_ns,allocation_supported,alloc_bytes_per_query,gc_supported,gc_collections_delta,gc_millis_delta,samples,warmups,checksum";
            Files.writeString(processFile, header + "\n" + String.join("\n", phaseRows) + "\n" + lifecycleRow(cfg, prepared));
            System.out.println("RESULT " + processFile.toAbsolutePath());
        } finally {
            deleteTree(base);
        }
    }

    private static Prepared prepare(Config cfg, Path base) throws Exception {
        PlatformStoragePathProvider paths = new PlatformStoragePathProvider(base);
        paths.ensureDirectories();
        JsonRecordPayloadCodec codec = new JsonRecordPayloadCodec();
        long writeStart = System.nanoTime();
        try (SegmentWriter writer = SegmentWriter.createNew(paths.segmentsDir(), 1L, BASE.toEpochMilli(), MAX_PAYLOAD)) {
            EvidenceBundle meta = new EvidenceBundle("1", "bundle-0", BASE, List.of(), EvidenceCompleteness.builder().build());
            writer.appendRecord(SegmentFormat.RECORD_TYPE_BUNDLE_META, codec.encodeBundleMeta(meta), BASE.toEpochMilli());
            for (int i = 0; i < cfg.entries; i++) {
                EvidenceEvent event = event(i, cfg.shape);
                writer.appendRecord(SegmentFormat.RECORD_TYPE_EVENT, codec.encodeEvent(bundle(i, cfg.shape), event), event.timing().observedAt().toEpochMilli());
            }
            writer.sync(SyncMode.FSYNC_PER_BATCH);
        }
        long recoveryStart = System.nanoTime();
        SegmentRecovery.RecoveryResult recovered = new SegmentRecovery(MAX_PAYLOAD).recover(paths);
        long recoveryNanos = System.nanoTime() - recoveryStart;
        LocalMetadataIndex index = new LocalMetadataIndex();
        long rebuildStart = System.nanoTime();
        index.rebuildFromRecoveredSegments(recovered.segments(), codec);
        long rebuildNanos = System.nanoTime() - rebuildStart;
        long serviceStart = System.nanoTime();
        EvidenceQueryService service = new EvidenceQueryService(paths, index, codec, new SegmentPinRegistry(), new StorageHealthMetrics(), recovered.warnings(), MAX_PAYLOAD, 10_000);
        long serviceNanos = System.nanoTime() - serviceStart;
        return new Prepared(service, System.nanoTime() - writeStart, recoveryNanos, rebuildNanos, serviceNanos);
    }

    private static List<Case> cases(Config cfg) {
        int n = Math.max(0, Math.min(cfg.entries - 1, cfg.entries / 2));
        String trace = trace(n, cfg.shape), tx = value("tx", n, cfg.shape), corr = value("corr", n, cfg.shape), entity = value("entity", n, cfg.shape);
        String service = "svc-" + (cfg.shape.equals("minimal") ? 0 : n % 10);
        Instant from = BASE.plusMillis(cfg.entries / 4L), to = from.plusMillis(cfg.entries / 2L);
        boolean full = !cfg.shape.equals("minimal");
        return List.of(
            Case.query("firstPage", EvidenceQuery.builder().limit(PAGE_SIZE).build(), true),
            Case.query("eventId", EvidenceQuery.builder().eventId("event-" + n).build(), true),
            Case.query("bundleId", EvidenceQuery.builder().bundleId("bundle-0").limit(PAGE_SIZE).build(), true),
            Case.query("traceId", EvidenceQuery.builder().traceId(trace).limit(PAGE_SIZE).build(), full),
            Case.query("transactionId", EvidenceQuery.builder().transactionId(tx).limit(PAGE_SIZE).build(), full),
            Case.query("correlationId", EvidenceQuery.builder().correlationId(corr).limit(PAGE_SIZE).build(), full),
            Case.query("entityType", EvidenceQuery.builder().entityType("workflow").limit(PAGE_SIZE).build(), full),
            Case.query("entityId", EvidenceQuery.builder().entityId(entity).limit(PAGE_SIZE).build(), full),
            Case.query("eventType", EvidenceQuery.builder().eventType(EventType.SERVICE_OPERATION).limit(PAGE_SIZE).build(), true),
            Case.query("serviceName", EvidenceQuery.builder().serviceName(service).limit(PAGE_SIZE).build(), true),
            Case.query("timeRange", EvidenceQuery.builder().fromObservedAt(from).toObservedAt(to).limit(PAGE_SIZE).build(), true),
            Case.query("combined", EvidenceQuery.builder().traceId(trace).entityType("workflow").eventType(EventType.SERVICE_OPERATION).serviceName(service).limit(PAGE_SIZE).build(), full),
            Case.runner("pagination", s -> { String cursor = null; long checksum = 1; for (int i = 0; i < PAGE_COUNT; i++) { EvidenceQueryResult r = s.query(EvidenceQuery.builder().limit(PAGE_SIZE).cursor(cursor).build()); checksum = checksum * 31 + checksumEvents(r.events()); if (i < PAGE_COUNT - 1 && r.nextCursor().isEmpty()) throw new IllegalStateException("pagination ended before five pages"); cursor = r.nextCursor().orElse(null); } return checksum; }, true),
            Case.runner("bundleReplay", s -> s.replayBundle("bundle-0").map(b -> { if (!b.completeness().stateSnapshotComplete()) throw new IllegalStateException("unexpected incomplete replay"); return checksumEvents(b.events()); }).orElseThrow(), true)
        );
    }

    private static PhaseResult measure(Case c, EvidenceQueryService service, int samples) throws IOException {
        long[] times = new long[samples];
        boolean allocSupported = false;
        long allocationStart = -1, allocationEnd = -1;
        java.lang.management.ThreadMXBean base = ManagementFactory.getThreadMXBean();
        ThreadMXBean allocation = base instanceof ThreadMXBean t && t.isThreadAllocatedMemorySupported() ? t : null;
        if (allocation != null) { if (!allocation.isThreadAllocatedMemoryEnabled()) allocation.setThreadAllocatedMemoryEnabled(true); allocSupported = allocation.isThreadAllocatedMemoryEnabled(); allocationStart = allocation.getThreadAllocatedBytes(Thread.currentThread().threadId()); }
        Gc before = gc();
        long checksum = 1;
        long[] resultChecksums = new long[samples];
        for (int i = 0; i < samples; i++) { long start = System.nanoTime(); long resultChecksum = c.run(service); resultChecksums[i] = resultChecksum; checksum = checksum * 31 + resultChecksum; times[i] = System.nanoTime() - start; }
        Gc after = gc();
        if (allocation != null) allocationEnd = allocation.getThreadAllocatedBytes(Thread.currentThread().threadId());
        Arrays.sort(times);
        require(samples > 0 && percentile(times, .50) == nearestRank(times, .50));
        StringBuilder latency = new StringBuilder();
        for (int i = 0; i < times.length; i++) latency.append(i + 1).append(',').append(times[i]).append(',').append(resultChecksums[i]).append('\n');
        long total = 0; for (long t : times) total += t;
        long allocPer = allocSupported ? (allocationEnd - allocationStart) / samples : -1;
        return new PhaseResult(percentile(times, .50), percentile(times, .95), percentile(times, .99), total / samples, times[0], times[times.length - 1], allocSupported, allocPer, before.supported && after.supported, after.collections - before.collections, after.millis - before.millis, checksum, latency.toString());
    }

    private static long percentile(long[] sorted, double p) { return sorted[nearestRankIndex(sorted.length, p)]; }
    private static long nearestRank(long[] sorted, double p) { return percentile(sorted, p); }
    private static int nearestRankIndex(int count, double p) { return Math.max(0, Math.min(count - 1, (int) Math.ceil(p * count) - 1)); }
    private static void selfCheckPercentiles() { long[] x = {1, 2, 3, 4}; require(percentile(x, .50) == 2); require(percentile(x, .95) == 4); require(percentile(x, .99) == 4); }
    private static Gc gc() { long c = 0, m = 0; boolean supported = false; for (GarbageCollectorMXBean b : ManagementFactory.getGarbageCollectorMXBeans()) { if (b.getCollectionCount() >= 0) { supported = true; c += b.getCollectionCount(); } if (b.getCollectionTime() >= 0) m += b.getCollectionTime(); } return new Gc(supported, c, m); }
    private static String lifecycleRow(Config c, Prepared p) { return "# lifecycle,write_and_seal_ms=" + nanosMs(p.writeNanos) + ",segment_recovery_ms=" + nanosMs(p.recoveryNanos) + ",index_rebuild_ms=" + nanosMs(p.rebuildNanos) + ",query_service_construction_ms=" + nanosMs(p.serviceNanos); }
    private static String emptyFields(int count) { return String.join(",", java.util.Collections.nCopies(count, "")); }
    private static String nanosMs(long n) { return String.format(Locale.ROOT, "%.3f", n / 1_000_000.0); }
    private static EvidenceEvent event(int i, String shape) { var e = ExecutionContext.builder(); if (!shape.equals("minimal")) e.traceId(trace(i, shape)).transactionId(value("tx", i, shape)).correlationId(value("corr", i, shape)).entityType("workflow").entityId(value("entity", i, shape)); return EvidenceEvent.builder().eventId("event-" + i).eventType(EventType.SERVICE_OPERATION).timing(TimestampInfo.of(BASE.plusMillis(i), ClockSource.SYSTEM)).service(ServiceIdentity.of("svc-" + (shape.equals("minimal") ? 0 : i % 10))).execution(e.build()).operation(new OperationInfo("op", OperationKind.INTERNAL, Outcome.SUCCESS)).attribute("n", AttributeValue.ofInteger(i)).provenance(EvidenceProvenance.direct(EvidenceOrigin.EXPLICIT_API, "bench", "1")).build(); }
    private static String bundle(int i, String shape) { return shape.equals("minimal") || shape.equals("full-unique") ? "bundle-" + i : "bundle-" + i % 100; }
    private static String value(String p, int i, String shape) { int n = shape.equals("duplicate") ? i % 100 : i; return p + "-" + n; }
    private static String trace(int i, String shape) { int n = shape.equals("duplicate") ? i % 100 : i; return String.format(Locale.ROOT, "%032x", n + 1); }
    private static String fileStem(Config c) { return c.entries + "-" + c.shape + "-rep" + c.repetition; }
    private static void deleteTree(Path p) throws IOException { try (var s = Files.walk(p)) { s.sorted(Comparator.reverseOrder()).forEach(x -> { try { Files.deleteIfExists(x); } catch (IOException ignored) {} }); } }
    private static void require(boolean ok) { if (!ok) throw new IllegalStateException("benchmark self-check failed"); }

    private record Prepared(EvidenceQueryService service, long writeNanos, long recoveryNanos, long rebuildNanos, long serviceNanos) {}
    private record Gc(boolean supported, long collections, long millis) {}
    private record PhaseResult(long p50, long p95, long p99, long mean, long min, long max, boolean allocSupported, long allocPer, boolean gcSupported, long gcCollections, long gcMillis, long checksum, String latencyCsv) { String csvFields(int samples, int warmups) { return p50 + "," + p95 + "," + p99 + "," + mean + "," + min + "," + max + "," + allocSupported + "," + allocPer + "," + gcSupported + "," + gcCollections + "," + gcMillis + "," + samples + "," + warmups + "," + checksum; } }
    private record Case(String name, Runner runner, boolean applicable) { static Case query(String n, EvidenceQuery q, boolean a) { return new Case(n, s -> checksumEvents(s.query(q).events()), a); } static Case runner(String n, Runner r, boolean a) { return new Case(n, r, a); } long run(EvidenceQueryService s) throws IOException { return runner.run(s); } }
    private static long checksumEvents(List<EvidenceEvent> events) { long checksum = events.size(); for (EvidenceEvent event : events) checksum = checksum * 31 + event.eventId().hashCode(); return checksum; }
    private interface Runner { long run(EvidenceQueryService service) throws IOException; }
    private record Config(int entries, String shape, int repetition, int warmups, int samples, Path output) { static Config parse(String[] a) { if (a.length < 3) throw new IllegalArgumentException("entries shape repetition [warmups] [samples] [output]"); return new Config(Integer.parseInt(a[0]), a[1], Integer.parseInt(a[2]), a.length > 3 ? Integer.parseInt(a[3]) : 10, a.length > 4 ? Integer.parseInt(a[4]) : 1000, Path.of(a.length > 5 ? a[5] : "scratch/bench/stage-5c-g3/raw")); } }
}
