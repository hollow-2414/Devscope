package io.devscope.api.invariant;

import java.util.List;

/**
 * Read-only view over normalized domain state transitions preserving repeated operations
 * and source provenance.
 */
public interface StateHistoryView {

    List<StateTransitionView> transitions();

    List<StateTransitionView> transitionsForEntity(String entityType, String entityId);
}
