package io.devscope.storage.query;

import io.devscope.api.evidence.ClockSource;
import io.devscope.api.evidence.EventType;
import io.devscope.api.evidence.EvidenceOrigin;
import io.devscope.api.evidence.OperationKind;
import io.devscope.api.evidence.Outcome;
import io.devscope.evidence.completeness.EvidenceCompleteness;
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
import io.devscope.storage.retention.SegmentPinRegistry;
import io.devscope.storage.retention.StorageHealthMetrics;
import io.devscope.storage.segment.JsonRecordPayloadCodec;
import io.devscope.storage.segment.RecordPayloadCodec;
import io.devscope.storage.segment.SegmentFormat;
import io.devscope.storage.segment.SegmentRecovery;
import io.devscope.storage.segment.SegmentWriter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class BoundedBundleReplayTest {

    @TempDir
    Path tempDir;

    @Test
    void rejectsEventCountBeforeDecodingEvents() throws IOException {
        Fixture fixture = fixture(2, new JsonRecordPayloadCodec());
        CountingCodec codec = new CountingCodec(new JsonRecordPayloadCodec());
        EvidenceQueryService service = fixture.service(codec);

        BoundedBundleReplay result = service.replayBundle(fixture.bundle.bundleId(), new ReplayBudget(1, 1_000_000));

        assertThat(result.status()).isEqualTo(BundleReplayStatus.LIMIT_EXCEEDED);
        assertThat(result.bundle()).isEmpty();
        assertThat(codec.eventDecodes()).hasValue(0);
        assertThat(fixture.pins.pinnedSegmentIds()).isEmpty();
    }

    @Test
    void rejectsPayloadBudgetIncrementallyWithoutReturningPartialEvidence() throws IOException {
        JsonRecordPayloadCodec codec = new JsonRecordPayloadCodec();
        Fixture fixture = fixture(2, codec);
        long metadataBytes = codec.encodeBundleMeta(fixture.bundle).length;
        long firstEventBytes = codec.encodeEvent(fixture.bundle.bundleId(), fixture.bundle.events().get(0)).length;
        CountingCodec counting = new CountingCodec(codec);

        BoundedBundleReplay result = fixture.service(counting).replayBundle(
            fixture.bundle.bundleId(), new ReplayBudget(10, metadataBytes + firstEventBytes - 1)
        );

        assertThat(result.status()).isEqualTo(BundleReplayStatus.LIMIT_EXCEEDED);
        assertThat(result.bundle()).isEmpty();
        assertThat(result.decodedPayloadBytes()).isEqualTo(metadataBytes);
        assertThat(counting.eventDecodes()).hasValue(0);
        assertThat(fixture.pins.pinnedSegmentIds()).isEmpty();
    }

    @Test
    void preservesOrderCompletenessAndReportsExactPayloadBytes() throws IOException {
        Fixture fixture = fixture(2, new JsonRecordPayloadCodec());
        JsonRecordPayloadCodec codec = new JsonRecordPayloadCodec();
        long expectedBytes = codec.encodeBundleMeta(fixture.bundle).length;
        for (EvidenceEvent event : fixture.bundle.events()) {
            expectedBytes += codec.encodeEvent(fixture.bundle.bundleId(), event).length;
        }

        BoundedBundleReplay result = fixture.service(codec).replayBundle(
            fixture.bundle.bundleId(), new ReplayBudget(2, expectedBytes)
        );

        assertThat(result.status()).isEqualTo(BundleReplayStatus.REPLAYED);
        assertThat(result.bundle()).contains(fixture.bundle);
        assertThat(result.eventCount()).isEqualTo(2);
        assertThat(result.decodedPayloadBytes()).isEqualTo(expectedBytes);
        assertThat(fixture.pins.pinnedSegmentIds()).isEmpty();
    }

    @Test
    void missingSegmentIsUnavailableAndDoesNotLeakPins() throws IOException {
        Fixture fixture = fixture(2, new JsonRecordPayloadCodec());
        Files.delete(fixture.segment);

        BoundedBundleReplay result = fixture.service(new JsonRecordPayloadCodec()).replayBundle(
            fixture.bundle.bundleId(), new ReplayBudget(10, 1_000_000)
        );

        assertThat(result.status()).isEqualTo(BundleReplayStatus.UNAVAILABLE);
        assertThat(result.bundle()).isEmpty();
        assertThat(fixture.pins.pinnedSegmentIds()).isEmpty();
    }

    @Test
    void decoderFailureIsInvalidAndStoreCanStillBeUsed() throws IOException {
        Fixture fixture = fixture(1, new JsonRecordPayloadCodec());
        RecordPayloadCodec failingCodec = new CountingCodec(new JsonRecordPayloadCodec()) {
            @Override
            public StoredEventRecord decodeEvent(byte[] payload) {
                throw new IllegalArgumentException("malformed event");
            }
        };

        BoundedBundleReplay result = fixture.service(failingCodec).replayBundle(
            fixture.bundle.bundleId(), new ReplayBudget(10, 1_000_000)
        );

        assertThat(result.status()).isEqualTo(BundleReplayStatus.INVALID);
        assertThat(result.bundle()).isEmpty();
        assertThat(fixture.pins.pinnedSegmentIds()).isEmpty();
        assertThat(fixture.service(new JsonRecordPayloadCodec()).replayBundle(fixture.bundle.bundleId()))
            .contains(fixture.bundle);
    }

    @Test
    void metadataDecoderFailureIsInvalid() throws IOException {
        Fixture fixture = fixture(1, new JsonRecordPayloadCodec());
        RecordPayloadCodec failingCodec = new CountingCodec(new JsonRecordPayloadCodec()) {
            @Override
            public EvidenceBundle decodeBundleMeta(byte[] payload) {
                throw new IllegalArgumentException("malformed metadata");
            }
        };

        BoundedBundleReplay result = fixture.service(failingCodec).replayBundle(
            fixture.bundle.bundleId(), new ReplayBudget(10, 1_000_000)
        );

        assertThat(result.status()).isEqualTo(BundleReplayStatus.INVALID);
        assertThat(result.bundle()).isEmpty();
        assertThat(fixture.pins.pinnedSegmentIds()).isEmpty();
    }

    @Test
    void unknownBundleIsNotFound() throws IOException {
        Fixture fixture = fixture(1, new JsonRecordPayloadCodec());
        BoundedBundleReplay result = fixture.service(new JsonRecordPayloadCodec()).replayBundle(
            "does-not-exist", new ReplayBudget(10, 1_000_000)
        );
        assertThat(result.status()).isEqualTo(BundleReplayStatus.NOT_FOUND);
        assertThat(result.failure()).isEmpty();
    }

    private Fixture fixture(int eventCount, RecordPayloadCodec writeCodec) throws IOException {
        PlatformStoragePathProvider paths = new PlatformStoragePathProvider(tempDir);
        paths.ensureDirectories();
        Instant start = Instant.parse("2026-12-09T10:00:00Z");
        List<EvidenceEvent> events = java.util.stream.IntStream.range(0, eventCount)
            .mapToObj(i -> event("evt-" + i, start.plusNanos(i + 1L)))
            .toList();
        EvidenceBundle bundle = new EvidenceBundle(
            "1", "bounded-" + eventCount, start, events, EvidenceCompleteness.builder().build()
        );
        Path segment;
        try (SegmentWriter writer = SegmentWriter.createNew(paths.segmentsDir(), 1L, start.toEpochMilli(), 64 * 1024)) {
            segment = paths.segmentsDir().resolve(SegmentFormat.segmentFileName(1L));
            writer.appendRecord(SegmentFormat.RECORD_TYPE_BUNDLE_META, writeCodec.encodeBundleMeta(bundle), start.toEpochMilli());
            for (EvidenceEvent event : events) {
                writer.appendRecord(SegmentFormat.RECORD_TYPE_EVENT,
                    writeCodec.encodeEvent(bundle.bundleId(), event), event.timing().observedAt().toEpochMilli());
            }
            writer.sync(SyncMode.FSYNC_PER_BATCH);
        }
        SegmentRecovery.RecoveryResult recovered = new SegmentRecovery(64 * 1024).recover(paths);
        LocalMetadataIndex index = new LocalMetadataIndex();
        index.rebuildFromRecoveredSegments(recovered.segments(), writeCodec);
        SegmentPinRegistry pins = new SegmentPinRegistry();
        return new Fixture(paths, bundle, segment, index, pins, recovered.warnings());
    }

    private static EvidenceEvent event(String id, Instant observedAt) {
        return EvidenceEvent.builder()
            .eventId(id).eventType(EventType.DOMAIN_STATE_CHANGE)
            .timing(TimestampInfo.of(observedAt, ClockSource.SYSTEM)).service(ServiceIdentity.of("svc"))
            .execution(ExecutionContext.builder().entityType("order").entityId("order-1").build())
            .operation(new OperationInfo("order.advance", OperationKind.INTERNAL, Outcome.SUCCESS))
            .provenance(EvidenceProvenance.direct(EvidenceOrigin.EXPLICIT_API, "test", "1"))
            .build();
    }

    private record Fixture(
        PlatformStoragePathProvider paths, EvidenceBundle bundle, Path segment,
        LocalMetadataIndex index, SegmentPinRegistry pins, List<SegmentRecovery.RecoveryWarning> warnings
    ) {
        EvidenceQueryService service(RecordPayloadCodec codec) {
            return new EvidenceQueryService(paths, index, codec, pins, new StorageHealthMetrics(), warnings, 64 * 1024, 100);
        }
    }

    private static class CountingCodec implements RecordPayloadCodec {
        private final RecordPayloadCodec delegate;
        private final AtomicInteger eventDecodes = new AtomicInteger();

        private CountingCodec(RecordPayloadCodec delegate) { this.delegate = delegate; }
        AtomicInteger eventDecodes() { return eventDecodes; }
        @Override public byte[] encodeEvent(String bundleId, EvidenceEvent event) { return delegate.encodeEvent(bundleId, event); }
        @Override public StoredEventRecord decodeEvent(byte[] payload) { eventDecodes.incrementAndGet(); return delegate.decodeEvent(payload); }
        @Override public byte[] encodeBundleMeta(EvidenceBundle bundleMetaOnly) { return delegate.encodeBundleMeta(bundleMetaOnly); }
        @Override public EvidenceBundle decodeBundleMeta(byte[] payload) { return delegate.decodeBundleMeta(payload); }
    }
}
