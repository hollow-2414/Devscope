package io.devscope.storage.segment;

import io.devscope.evidence.codec.CanonicalJsonEvidenceCodec;
import io.devscope.evidence.model.EvidenceBundle;
import io.devscope.evidence.model.EvidenceEvent;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;

/**
 * Default Stage 3 {@link RecordPayloadCodec} encoding payloads as deterministic UTF-8 JSON
 * via {@link CanonicalJsonEvidenceCodec}, framed with length-prefixed {@code bundleId} metadata.
 */
public final class JsonRecordPayloadCodec implements RecordPayloadCodec {

    private final CanonicalJsonEvidenceCodec jsonCodec;

    public JsonRecordPayloadCodec() {
        this(new CanonicalJsonEvidenceCodec());
    }

    public JsonRecordPayloadCodec(CanonicalJsonEvidenceCodec jsonCodec) {
        this.jsonCodec = Objects.requireNonNull(jsonCodec, "jsonCodec must not be null");
    }

    @Override
    public byte[] encodeEvent(String bundleId, EvidenceEvent event) {
        Objects.requireNonNull(bundleId, "bundleId must not be null");
        byte[] bundleBytes = bundleId.getBytes(StandardCharsets.UTF_8);
        byte[] eventBytes = jsonCodec.serializeEvent(event).getBytes(StandardCharsets.UTF_8);
        ByteBuffer buf = ByteBuffer.allocate(4 + bundleBytes.length + eventBytes.length);
        buf.putInt(bundleBytes.length);
        buf.put(bundleBytes);
        buf.put(eventBytes);
        return buf.array();
    }

    @Override
    public StoredEventRecord decodeEvent(byte[] payload) {
        ByteBuffer buf = ByteBuffer.wrap(payload);
        if (buf.remaining() < 4) {
            throw new IllegalArgumentException("Corrupt event record payload: missing bundleId length");
        }
        int bundleLen = buf.getInt();
        if (bundleLen < 0 || bundleLen > buf.remaining()) {
            throw new IllegalArgumentException("Corrupt event record payload: invalid bundleId length " + bundleLen);
        }
        byte[] bundleBytes = new byte[bundleLen];
        buf.get(bundleBytes);
        byte[] eventBytes = new byte[buf.remaining()];
        buf.get(eventBytes);
        String bundleId = new String(bundleBytes, StandardCharsets.UTF_8);
        EvidenceEvent event = jsonCodec.deserializeEvent(new String(eventBytes, StandardCharsets.UTF_8));
        return new StoredEventRecord(bundleId, event);
    }

    @Override
    public byte[] encodeBundleMeta(EvidenceBundle bundle) {
        EvidenceBundle metaOnly = new EvidenceBundle(
            bundle.schemaVersion(),
            bundle.bundleId(),
            bundle.createdAt(),
            List.of(),
            bundle.completeness()
        );
        return jsonCodec.serializeBundle(metaOnly).getBytes(StandardCharsets.UTF_8);
    }

    @Override
    public EvidenceBundle decodeBundleMeta(byte[] payload) {
        return jsonCodec.deserializeBundle(new String(payload, StandardCharsets.UTF_8));
    }
}
