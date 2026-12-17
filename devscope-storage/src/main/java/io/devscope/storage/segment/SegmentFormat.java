package io.devscope.storage.segment;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.zip.CRC32C;

/**
 * Binary framing constants and helpers for {@code .dse} segment files.
 */
public final class SegmentFormat {

    public static final int SEGMENT_MAGIC = 0x44534731; // "DSG1"
    public static final int FOOTER_MAGIC = 0x44534631;  // "DSF1"
    public static final short FORMAT_VERSION = 1;

    public static final int HEADER_BYTES = 32;
    public static final int RECORD_HEADER_BYTES = 12;
    public static final int FOOTER_BYTES = 28;

    public static final byte RECORD_TYPE_EVENT = 1;
    public static final byte RECORD_TYPE_BUNDLE_META = 2;

    private SegmentFormat() {
    }

    public static String segmentFileName(long segmentId) {
        return String.format("%06d.dse", segmentId);
    }

    public static int crc32c(byte[] bytes) {
        CRC32C crc = new CRC32C();
        crc.update(bytes, 0, bytes.length);
        return (int) crc.getValue();
    }

    public static int crc32c(byte[] bytes, int offset, int length) {
        CRC32C crc = new CRC32C();
        crc.update(bytes, offset, length);
        return (int) crc.getValue();
    }

    public static ByteBuffer encodeHeader(long segmentId, long createdAtEpochMillis) {
        ByteBuffer buf = ByteBuffer.allocate(HEADER_BYTES);
        buf.putInt(SEGMENT_MAGIC);
        buf.putShort(FORMAT_VERSION);
        buf.putShort((short) 0); // flags
        buf.putLong(segmentId);
        buf.putLong(createdAtEpochMillis);
        int headerCrc = crc32c(buf.array(), 0, 24);
        buf.putInt(headerCrc);
        buf.putInt(0); // reserved
        buf.flip();
        return buf;
    }

    public static SegmentHeader decodeHeader(ByteBuffer buf) {
        if (buf.remaining() < HEADER_BYTES) {
            throw new CorruptSegmentException("Segment header truncated: " + buf.remaining() + " bytes");
        }
        byte[] raw = new byte[HEADER_BYTES];
        buf.get(raw);
        ByteBuffer view = ByteBuffer.wrap(raw);
        int magic = view.getInt();
        if (magic != SEGMENT_MAGIC) {
            throw new CorruptSegmentException("Invalid segment magic: 0x" + Integer.toHexString(magic));
        }
        short version = view.getShort();
        if (version != FORMAT_VERSION) {
            throw new CorruptSegmentException("Unsupported segment format version: " + version);
        }
        short flags = view.getShort();
        long segmentId = view.getLong();
        long createdAtMillis = view.getLong();
        int storedCrc = view.getInt();
        int computedCrc = crc32c(raw, 0, 24);
        if (storedCrc != computedCrc) {
            throw new CorruptSegmentException("Segment header CRC32C mismatch");
        }
        return new SegmentHeader(segmentId, version, flags, createdAtMillis);
    }

    public static ByteBuffer encodeFooter(long recordCount, long minObservedAtMillis, long maxObservedAtMillis) {
        ByteBuffer buf = ByteBuffer.allocate(FOOTER_BYTES);
        buf.putInt(FOOTER_MAGIC);
        buf.putLong(recordCount);
        buf.putLong(minObservedAtMillis);
        buf.putLong(maxObservedAtMillis);
        buf.flip();
        return buf;
    }

    public record SegmentHeader(long segmentId, short formatVersion, short flags, long createdAtEpochMillis) {
    }

    public static final class CorruptSegmentException extends RuntimeException {
        public CorruptSegmentException(String message) {
            super(message);
        }

        public CorruptSegmentException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
