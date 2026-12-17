package io.devscope.storage.segment;

import io.devscope.storage.config.PlatformStoragePathProvider;
import io.devscope.storage.config.SyncMode;

import java.io.Closeable;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Objects;

/**
 * Sequential writer for a single {@code .dse} segment file.
 * Creates segments via {@code .dse.tmp} + atomic rename, frames records with length + CRC32C,
 * and writes a footer + {@code force(true)} on seal/close.
 */
public final class SegmentWriter implements Closeable {

    private final long segmentId;
    private final Path segmentPath;
    private final FileChannel channel;
    private final int maxPayloadBytes;
    private long currentOffset;
    private long recordCount;
    private long minObservedAtMillis = Long.MAX_VALUE;
    private long maxObservedAtMillis = Long.MIN_VALUE;
    private boolean sealed;
    private boolean closed;

    private SegmentWriter(
        long segmentId,
        Path segmentPath,
        FileChannel channel,
        int maxPayloadBytes,
        long initialOffset,
        long initialRecordCount
    ) {
        this.segmentId = segmentId;
        this.segmentPath = segmentPath;
        this.channel = channel;
        this.maxPayloadBytes = maxPayloadBytes;
        this.currentOffset = initialOffset;
        this.recordCount = initialRecordCount;
    }

    public static SegmentWriter createNew(
        Path segmentsDir,
        long segmentId,
        long createdAtEpochMillis,
        int maxPayloadBytes
    ) throws IOException {
        Objects.requireNonNull(segmentsDir, "segmentsDir must not be null");
        String finalName = SegmentFormat.segmentFileName(segmentId);
        Path tmpPath = segmentsDir.resolve(finalName + ".tmp");
        Path finalPath = segmentsDir.resolve(finalName);

        try (FileChannel tmpChannel = FileChannel.open(
            tmpPath,
            StandardOpenOption.CREATE_NEW,
            StandardOpenOption.WRITE
        )) {
            ByteBuffer header = SegmentFormat.encodeHeader(segmentId, createdAtEpochMillis);
            writeFully(tmpChannel, header);
            tmpChannel.force(true);
        }

        try {
            Files.move(tmpPath, finalPath, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmpPath, finalPath, StandardCopyOption.REPLACE_EXISTING);
        }
        PlatformStoragePathProvider.restrictToOwnerOnly(finalPath, false);

        FileChannel channel = FileChannel.open(finalPath, StandardOpenOption.READ, StandardOpenOption.WRITE);
        channel.position(SegmentFormat.HEADER_BYTES);
        return new SegmentWriter(segmentId, finalPath, channel, maxPayloadBytes, SegmentFormat.HEADER_BYTES, 0L);
    }

    public static SegmentWriter openExistingActive(
        Path segmentPath,
        long segmentId,
        long validOffset,
        long validRecordCount,
        int maxPayloadBytes
    ) throws IOException {
        FileChannel channel = FileChannel.open(segmentPath, StandardOpenOption.READ, StandardOpenOption.WRITE);
        channel.position(validOffset);
        return new SegmentWriter(segmentId, segmentPath, channel, maxPayloadBytes, validOffset, validRecordCount);
    }

    public synchronized long appendRecord(byte recordType, byte[] payload, long observedAtEpochMillis) throws IOException {
        if (closed) {
            throw new IllegalStateException("Segment " + segmentId + " is already closed");
        }
        if (sealed) {
            throw new IllegalStateException("Segment " + segmentId + " is already sealed");
        }
        Objects.requireNonNull(payload, "payload must not be null");
        if (payload.length > maxPayloadBytes) {
            throw new IllegalArgumentException(
                "Record payload size " + payload.length + " exceeds maxRecordPayloadBytes " + maxPayloadBytes
            );
        }

        long recordOffset = currentOffset;
        int crc = SegmentFormat.crc32c(payload);
        ByteBuffer frame = ByteBuffer.allocate(SegmentFormat.RECORD_HEADER_BYTES + payload.length);
        frame.put(recordType);
        frame.put((byte) 0); // flags
        frame.putShort((short) 0); // reserved
        frame.putInt(payload.length);
        frame.putInt(crc);
        frame.put(payload);
        frame.flip();

        writeFully(channel, frame);
        currentOffset += SegmentFormat.RECORD_HEADER_BYTES + payload.length;
        recordCount++;
        if (observedAtEpochMillis >= 0) {
            minObservedAtMillis = Math.min(minObservedAtMillis, observedAtEpochMillis);
            maxObservedAtMillis = Math.max(maxObservedAtMillis, observedAtEpochMillis);
        }
        return recordOffset;
    }

    public synchronized void sync(SyncMode syncMode) throws IOException {
        if (closed) {
            throw new IllegalStateException("Segment " + segmentId + " is already closed");
        }
        switch (syncMode) {
            case BATCH_FLUSH -> channel.force(false);
            case FSYNC_PER_BATCH -> channel.force(true);
            case FSYNC_ON_ROTATION_AND_SHUTDOWN -> {
                // Deferred until seal() / close()
            }
        }
    }

    public synchronized void seal() throws IOException {
        if (closed) {
            throw new IllegalStateException("Segment " + segmentId + " is already closed");
        }
        if (sealed) {
            return;
        }
        long minTs = minObservedAtMillis == Long.MAX_VALUE ? 0L : minObservedAtMillis;
        long maxTs = maxObservedAtMillis == Long.MIN_VALUE ? 0L : maxObservedAtMillis;
        ByteBuffer footer = SegmentFormat.encodeFooter(recordCount, minTs, maxTs);
        writeFully(channel, footer);
        channel.force(true);
        sealed = true;
    }

    @Override
    public synchronized void close() throws IOException {
        if (closed) {
            return;
        }
        if (!sealed) {
            seal();
        }
        channel.close();
        closed = true;
    }

    public long segmentId() {
        return segmentId;
    }

    public Path segmentPath() {
        return segmentPath;
    }

    public synchronized long currentOffset() {
        return currentOffset;
    }

    public synchronized long recordCount() {
        return recordCount;
    }

    private static void writeFully(FileChannel channel, ByteBuffer buffer) throws IOException {
        while (buffer.hasRemaining()) {
            channel.write(buffer);
        }
    }
}
