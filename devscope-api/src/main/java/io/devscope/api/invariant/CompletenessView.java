package io.devscope.api.invariant;

import java.util.Set;

/**
 * Read-only view of evidence completeness metadata for an evaluation context.
 */
public interface CompletenessView {

    Set<String> expectedSources();

    Set<String> observedSources();

    Set<String> missingSources();

    long droppedEventCount();

    long queueOverflowCount();

    boolean samplingApplied();

    int unsupportedEventCount();

    boolean clockUncertainty();

    boolean transactionBoundaryKnown();

    boolean correlationKnown();

    boolean stateSnapshotComplete();

    default boolean hasAnyLossOrOverflow() {
        return droppedEventCount() > 0 || queueOverflowCount() > 0;
    }
}
