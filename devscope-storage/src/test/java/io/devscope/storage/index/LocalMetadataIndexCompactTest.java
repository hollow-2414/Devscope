package io.devscope.storage.index;

import io.devscope.api.evidence.EventType;
import io.devscope.storage.config.DuplicateEventPolicy;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class LocalMetadataIndexCompactTest {

    @Test
    void snapshotsRemainStableAndRowsPreserveDuplicateAndSegmentSemantics() {
        LocalMetadataIndex index = new LocalMetadataIndex();
        EventIndexEntry first = entry("event-1", "bundle-1", 1L, 64L, "trace-1");
        EventIndexEntry second = entry("event-2", "bundle-1", 2L, 64L, "trace-1");
        index.indexEvent(first);
        index.indexEvent(second);
        index.publishSnapshot();
        LocalMetadataIndex.IndexSnapshot beforeAppend = index.snapshot();

        assertThat(beforeAppend.orderedEntries()).extracting(EventIndexEntry::eventId)
            .containsExactly("event-1", "event-2");
        assertThat(beforeAppend.rowsForBundleId("bundle-1")).hasSize(2);
        assertThat(index.checkDuplicate("event-1", 1, DuplicateEventPolicy.IGNORE_IDEMPOTENT))
            .isEqualTo(LocalMetadataIndex.DuplicateCheckResult.DUPLICATE_IGNORED);
        assertThat(index.checkDuplicate("event-1", 999, DuplicateEventPolicy.IGNORE_IDEMPOTENT))
            .isEqualTo(LocalMetadataIndex.DuplicateCheckResult.CONFLICTING_PAYLOAD);

        index.indexEvent(entry("event-3", "bundle-2", 3L, 64L, "trace-2"));
        index.publishSnapshot();
        assertThat(beforeAppend.orderedEntries()).hasSize(2);
        assertThat(index.snapshot().orderedEntries()).hasSize(3);

        index.removeSegment(1L);
        LocalMetadataIndex.IndexSnapshot afterRemoval = index.snapshot();
        assertThat(afterRemoval.orderedEntries()).extracting(EventIndexEntry::eventId)
            .containsExactly("event-2", "event-3");
        assertThat(afterRemoval.findByEventId("event-1")).isEmpty();
    }

    private static EventIndexEntry entry(String eventId, String bundleId, long segmentId, long offset, String traceId) {
        return new EventIndexEntry(eventId, bundleId, segmentId, offset, 1,
            Instant.parse("2026-12-10T00:00:00Z"), EventType.SERVICE_OPERATION, "service-a",
            Optional.of(traceId), Optional.empty(), Optional.empty(), Optional.of("order"), Optional.of("entity-" + eventId));
    }
}
