package io.devscope.storage.segment;

import io.devscope.evidence.model.EvidenceBundle;
import io.devscope.evidence.model.EvidenceEvent;

/**
 * Pluggable payload codec for records stored inside {@code .dse} segment frames.
 */
public interface RecordPayloadCodec {

    byte[] encodeEvent(String bundleId, EvidenceEvent event);

    StoredEventRecord decodeEvent(byte[] payload);

    byte[] encodeBundleMeta(EvidenceBundle bundleMetaOnly);

    EvidenceBundle decodeBundleMeta(byte[] payload);

    record StoredEventRecord(String bundleId, EvidenceEvent event) {
    }
}
