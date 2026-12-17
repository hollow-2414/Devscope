package io.devscope.api.invariant;

import java.util.List;

/**
 * Pure, deterministic business or technical invariant evaluated over an immutable
 * {@link InvariantEvaluationContext}. Implementations must perform no I/O, no database queries,
 * no network calls, and no mutation of external state.
 */
public interface Invariant {

    String id();

    String version();

    String description();

    InvariantMetadata metadata();

    EvidenceRequirements requirements();

    List<InvariantEvaluationResult> evaluate(InvariantEvaluationContext context);

    default InvariantDescriptor descriptor() {
        return new InvariantDescriptor(id(), version(), description(), metadata(), requirements());
    }
}
