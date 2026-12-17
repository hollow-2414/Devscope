package io.devscope.storage.segment;

import io.devscope.api.evidence.ClockSource;
import io.devscope.api.evidence.EventType;
import io.devscope.api.evidence.EvidenceOrigin;
import io.devscope.api.evidence.OperationKind;
import io.devscope.api.evidence.Outcome;
import io.devscope.evidence.model.EvidenceEvent;
import io.devscope.evidence.model.EvidenceProvenance;
import io.devscope.evidence.model.OperationInfo;
import io.devscope.evidence.model.ServiceIdentity;
import io.devscope.evidence.model.TimestampInfo;
import io.devscope.storage.config.PlatformStoragePathProvider;
import io.devscope.storage.config.SyncMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class SegmentRecoveryTest {

    @TempDir
    Path tempDir;

    @Test
    void writesReadsAndRecoversValidRecordsAfterTruncatedTailAndCorruptSegment() throws IOException {
        PlatformStoragePathProvider paths = new PlatformStoragePathProvider(tempDir);
        paths.ensureDirectories();
        JsonRecordPayloadCodec codec = new JsonRecordPayloadCodec();

        Instant now = Instant.parse("2026-12-09T10:00:00Z");
        EvidenceEvent e1 = sampleEvent("evt-1", now);
        EvidenceEvent e2 = sampleEvent("evt-2", now.plusMillis(5));

        // Segment 1: cleanly sealed with 2 records
        try (SegmentWriter writer1 = SegmentWriter.createNew(paths.segmentsDir(), 1L, now.toEpochMilli(), 64 * 1024)) {
            writer1.appendRecord(SegmentFormat.RECORD_TYPE_EVENT, codec.encodeEvent("b-1", e1), now.toEpochMilli());
            writer1.appendRecord(SegmentFormat.RECORD_TYPE_EVENT, codec.encodeEvent("b-1", e2), now.plusMillis(5).toEpochMilli());
            writer1.sync(SyncMode.FSYNC_PER_BATCH);
        }

        // Segment 2: 1 valid record + simulated truncated tail
        EvidenceEvent e3 = sampleEvent("evt-3", now.plusMillis(10));
        Path seg2Path;
        try (SegmentWriter writer2 = SegmentWriter.createNew(paths.segmentsDir(), 2L, now.toEpochMilli(), 64 * 1024)) {
            writer2.appendRecord(SegmentFormat.RECORD_TYPE_EVENT, codec.encodeEvent("b-2", e3), now.plusMillis(10).toEpochMilli());
            seg2Path = writer2.segmentPath();
        }
        // Append corrupt trailing bytes after footer/record to simulate mid-write crash
        try (FileChannel ch = FileChannel.open(seg2Path, StandardOpenOption.WRITE, StandardOpenOption.APPEND)) {
            ch.write(ByteBuffer.wrap(new byte[]{1, 0, 0, 0, 0, 0, 0, 99, 1, 2, 3}));
        }

        // Segment 3: corrupt header -> entire segment must be quarantined
        Path badHeaderSeg = paths.segmentsDir().resolve("000003.dse");
        Files.write(badHeaderSeg, new byte[]{0x00, 0x01, 0x02, 0x03, 0x04});

        // Leftover tmp file
        Files.write(paths.segmentsDir().resolve("000004.dse.tmp"), new byte[]{1, 2, 3});

        SegmentRecovery recovery = new SegmentRecovery(64 * 1024);
        SegmentRecovery.RecoveryResult result = recovery.recover(paths);

        assertThat(result.segments()).hasSize(2);
        assertThat(result.segments().get(0).records()).hasSize(2);
        assertThat(result.segments().get(1).records()).hasSize(1);
        assertThat(codec.decodeEvent(result.segments().get(1).records().get(0).payload()).event().eventId())
            .isEqualTo("evt-3");

        assertThat(result.warnings()).hasSize(3);
        assertThat(Files.exists(badHeaderSeg)).isFalse();
        assertThat(Files.list(paths.quarantineDir()).count()).isEqualTo(3);
    }

    @Test
    void recoversCompletePrefixAfterAbruptTerminationDuringFrameWrite() throws IOException {
        PlatformStoragePathProvider paths = new PlatformStoragePathProvider(tempDir);
        paths.ensureDirectories();
        JsonRecordPayloadCodec codec = new JsonRecordPayloadCodec();
        Instant now = Instant.parse("2026-12-09T10:00:00Z");
        EvidenceEvent event = sampleEvent("evt-before-crash", now);
        byte[] payload = codec.encodeEvent("bundle-before-crash", event);
        Path segment = paths.segmentsDir().resolve(SegmentFormat.segmentFileName(1L));

        // Model the bytes left by a process killed mid-frame: a valid header and first frame,
        // followed by a partial next frame, with no footer or orderly SegmentWriter.close().
        try (FileChannel channel = FileChannel.open(segment,
            StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            ByteBuffer header = SegmentFormat.encodeHeader(1L, now.toEpochMilli());
            while (header.hasRemaining()) {
                channel.write(header);
            }
            ByteBuffer frame = ByteBuffer.allocate(SegmentFormat.RECORD_HEADER_BYTES + payload.length);
            frame.put(SegmentFormat.RECORD_TYPE_EVENT);
            frame.put((byte) 0);
            frame.putShort((short) 0);
            frame.putInt(payload.length);
            frame.putInt(SegmentFormat.crc32c(payload));
            frame.put(payload);
            frame.flip();
            while (frame.hasRemaining()) {
                channel.write(frame);
            }
            channel.write(ByteBuffer.wrap(new byte[] { SegmentFormat.RECORD_TYPE_EVENT, 0, 0, 0, 0 }));
            channel.force(false);
        }

        SegmentRecovery.RecoveryResult result = new SegmentRecovery(64 * 1024).recover(paths);

        assertThat(result.segments()).hasSize(1);
        assertThat(result.segments().get(0).sealed()).isFalse();
        assertThat(result.segments().get(0).records()).hasSize(1);
        assertThat(codec.decodeEvent(result.segments().get(0).records().get(0).payload()).event().eventId())
            .isEqualTo("evt-before-crash");
        assertThat(result.warnings()).hasSize(1);
        assertThat(Files.list(paths.quarantineDir()).count()).isEqualTo(1L);
    }

    private static EvidenceEvent sampleEvent(String id, Instant ts) {
        return EvidenceEvent.builder()
            .eventId(id)
            .eventType(EventType.SERVICE_OPERATION)
            .timing(TimestampInfo.of(ts, ClockSource.SYSTEM))
            .service(ServiceIdentity.of("svc"))
            .operation(new OperationInfo("op", OperationKind.INTERNAL, Outcome.SUCCESS))
            .provenance(EvidenceProvenance.direct(EvidenceOrigin.EXPLICIT_API, "test", "0.1"))
            .build();
    }
}
