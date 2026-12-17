package io.devscope.invariants.context;

import io.devscope.api.invariant.CompletenessView;
import io.devscope.evidence.completeness.EvidenceCompleteness;

import java.util.Objects;
import java.util.Set;

/**
 * Read-only adapter exposing {@link EvidenceCompleteness} through {@link CompletenessView}.
 */
public final class DefaultCompletenessView implements CompletenessView {

    private final EvidenceCompleteness completeness;

    public DefaultCompletenessView(EvidenceCompleteness completeness) {
        this.completeness = Objects.requireNonNull(completeness, "completeness must not be null");
    }

    @Override
    public Set<String> expectedSources() {
        return completeness.expectedSources();
    }

    @Override
    public Set<String> observedSources() {
        return completeness.observedSources();
    }

    @Override
    public Set<String> missingSources() {
        return completeness.missingSources();
    }

    @Override
    public long droppedEventCount() {
        return completeness.droppedEventCount();
    }

    @Override
    public long queueOverflowCount() {
        return completeness.queueOverflowCount();
    }

    @Override
    public boolean samplingApplied() {
        return completeness.samplingApplied();
    }

    @Override
    public int unsupportedEventCount() {
        return completeness.unsupportedEventCount();
    }

    @Override
    public boolean clockUncertainty() {
        return completeness.clockUncertainty();
    }

    @Override
    public boolean transactionBoundaryKnown() {
        return completeness.transactionBoundaryKnown();
    }

    @Override
    public boolean correlationKnown() {
        return completeness.correlationKnown();
    }

    @Override
    public boolean stateSnapshotComplete() {
        return completeness.stateSnapshotComplete();
    }
}
