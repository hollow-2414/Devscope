package io.devscope.storage.segment;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Reads framed records from a {@code .dse} segment file up to an optional committed offset
 * ceiling, verifying per-record {@code CRC32C} checksums.
 */
public final class SegmentReader {

    private final int maxPayloadBytes;

    public SegmentReader(int maxPayloadBytes) {
        if (maxPayloadBytes <= 0) {
            throw new IllegalArgumentException("maxPayloadBytes must be > 0");
        }
        this.maxPayloadBytes = maxPayloadBytes;
    }

    public SegmentScanResult scanSegment(Path segmentPath, long maxOffsetExclusive) throws IOException {
        Objects.requireNonNull(segmentPath, "segmentPath must not be null");
        try (FileChannel channel = FileChannel.open(segmentPath, StandardOpenOption.READ)) {
            long fileSize = channel.size();
            long limit = maxOffsetExclusive > 0 ? Math.min(fileSize, maxOffsetExclusive) : fileSize;

            if (limit < SegmentFormat.HEADER_BYTES) {
                throw new SegmentFormat.CorruptSegmentException(
                    "Segment file smaller than header: " + limit + " bytes"
                );
            }
            ByteBuffer headerBuf = ByteBuffer.allocate(SegmentFormat.HEADER_BYTES);
            readFully(channel, headerBuf, 0L);
            headerBuf.flip();
            SegmentFormat.SegmentHeader header = SegmentFormat.decodeHeader(headerBuf);

            List<RawSegmentRecord> records = new ArrayList<>();
            long pos = SegmentFormat.HEADER_BYTES;
            boolean sealed = false;
            String truncationReason = null;

            while (pos < limit) {
                if (limit - pos >= 4) {
                    ByteBuffer magicPeek = ByteBuffer.allocate(4);
                    readFully(channel, magicPeek, pos);
                    magicPeek.flip();
                    if (magicPeek.getInt() == SegmentFormat.FOOTER_MAGIC) {
                        if (limit - pos == SegmentFormat.FOOTER_BYTES) {
                            sealed = true;
                            pos += SegmentFormat.FOOTER_BYTES;
                            break;
                        }
                        truncationReason = "Truncated or trailing bytes at footer offset " + pos;
                        break;
                    }
                }

                if (limit - pos < SegmentFormat.RECORD_HEADER_BYTES) {
                    truncationReason = "Truncated record header at offset " + pos;
                    break;
                }

                ByteBuffer recHdr = ByteBuffer.allocate(SegmentFormat.RECORD_HEADER_BYTES);
                readFully(channel, recHdr, pos);
                recHdr.flip();

                byte recordType = recHdr.get();
                recHdr.get(); // flags
                recHdr.getShort(); // reserved
                int payloadLen = recHdr.getInt();
                int expectedCrc = recHdr.getInt();

                if (payloadLen <= 0 || payloadLen > maxPayloadBytes) {
                    truncationReason = "Invalid payload length " + payloadLen + " at offset " + pos;
                    break;
                }
                long payloadStart = pos + SegmentFormat.RECORD_HEADER_BYTES;
                if (payloadStart + payloadLen > limit) {
                    truncationReason = "Truncated record payload at offset " + pos;
                    break;
                }

                ByteBuffer payloadBuf = ByteBuffer.allocate(payloadLen);
                readFully(channel, payloadBuf, payloadStart);
                byte[] payload = payloadBuf.array();

                int actualCrc = SegmentFormat.crc32c(payload);
                if (actualCrc != expectedCrc) {
                    truncationReason = "CRC32C mismatch at offset " + pos;
                    break;
                }

                records.add(new RawSegmentRecord(header.segmentId(), pos, recordType, payload));
                pos = payloadStart + payloadLen;
            }

            return new SegmentScanResult(header, records, pos, sealed, truncationReason);
        }
    }

    public RawSegmentRecord readRecordAt(Path segmentPath, long offset) throws IOException {
        try (FileChannel channel = FileChannel.open(segmentPath, StandardOpenOption.READ)) {
            ByteBuffer recHdr = ByteBuffer.allocate(SegmentFormat.RECORD_HEADER_BYTES);
            readFully(channel, recHdr, offset);
            recHdr.flip();

            byte recordType = recHdr.get();
            recHdr.get();
            recHdr.getShort();
            int payloadLen = recHdr.getInt();
            int expectedCrc = recHdr.getInt();

            if (payloadLen <= 0 || payloadLen > maxPayloadBytes) {
                throw new SegmentFormat.CorruptSegmentException("Invalid payload length " + payloadLen);
            }
            ByteBuffer payloadBuf = ByteBuffer.allocate(payloadLen);
            readFully(channel, payloadBuf, offset + SegmentFormat.RECORD_HEADER_BYTES);
            byte[] payload = payloadBuf.array();
            if (SegmentFormat.crc32c(payload) != expectedCrc) {
                throw new SegmentFormat.CorruptSegmentException("CRC32C mismatch at offset " + offset);
            }
            return new RawSegmentRecord(-1L, offset, recordType, payload);
        }
    }

    private static void readFully(FileChannel channel, ByteBuffer dst, long position) throws IOException {
        long pos = position;
        while (dst.hasRemaining()) {
            int read = channel.read(dst, pos);
            if (read < 0) {
                break;
            }
            pos += read;
        }
    }

    public record RawSegmentRecord(long segmentId, long offset, byte recordType, byte[] payload) {
    }

    public record SegmentScanResult(
        SegmentFormat.SegmentHeader header,
        List<RawSegmentRecord> records,
        long validEndOffset,
        boolean sealed,
        String truncationReason
    ) {
    }
}
