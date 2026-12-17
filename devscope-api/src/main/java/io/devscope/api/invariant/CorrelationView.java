package io.devscope.api.invariant;

import java.util.List;

/**
 * Read-only correlation view surfacing association candidates separately from operation identity
 * and causal ordering.
 */
public interface CorrelationView {

    List<CorrelationMatch> findMatchesForEvent(String eventId);

    List<StateTransitionView> findStateTransitionsForEvent(String eventId);
}
