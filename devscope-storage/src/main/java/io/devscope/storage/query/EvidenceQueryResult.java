package io.devscope.storage.query;

import io.devscope.evidence.completeness.EvidenceCompleteness;
import io.devscope.evidence.model.EvidenceEvent;
import io.devscope.storage.segment.SegmentRecovery;

import java.util.List;
import java.util.Optional;

/**
 * Bounded query result carrying events in original recorded order, explicit completeness
 * metadata, optional pagination cursor, and any recovery warnings.
 */
public record EvidenceQueryResult(
    List<EvidenceEvent> events,
    EvidenceCompleteness completeness,
    Optional<String> nextCursor,
    boolean truncatedByLimit,
    List<SegmentRecovery.RecoveryWarning> recoveryWarnings
) {
    public EvidenceQueryResult {
        events = events == null ? List.of() : List.copyOf(events);
        recoveryWarnings = recoveryWarnings == null ? List.of() : List.copyOf(recoveryWarnings);
    }
}
