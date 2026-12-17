package io.devscope.invariants.families;

import io.devscope.api.evidence.Outcome;
import io.devscope.api.invariant.EvaluationBoundary;
import io.devscope.api.invariant.EvaluationReasonCode;
import io.devscope.api.invariant.EvaluationStatus;
import io.devscope.api.invariant.Invariant;
import io.devscope.api.invariant.InvariantEvaluationContext;
import io.devscope.api.invariant.InvariantEvaluationResult;
import io.devscope.api.invariant.ScopeIdentity;
import io.devscope.invariants.completeness.ScopeCompletenessEvaluator;

import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Shared helpers for built-in invariant families.
 */
final class FamilySupport {

    private FamilySupport() {
    }

    static Optional<InvariantEvaluationResult> checkTransactionBoundary(
        Invariant invariant,
        InvariantEvaluationContext context,
        EvaluationBoundary boundary,
        ScopeIdentity scope,
        Optional<String> transactionId,
        Outcome txOutcome,
        String eventId
    ) {
        if (boundary != EvaluationBoundary.TRANSACTION_COMMIT) {
            return Optional.empty();
        }
        if (transactionId.isEmpty() || txOutcome == Outcome.UNKNOWN) {
            return Optional.of(ScopeCompletenessEvaluator.result(
                invariant, context, scope, boundary,
                EvaluationStatus.INCONCLUSIVE,
                EvaluationReasonCode.UNKNOWN_TRANSACTION_OUTCOME,
                "Transaction outcome is missing or UNKNOWN for event '" + eventId + "'",
                List.of(), List.of(), Set.of("transaction.outcome")
            ));
        }
        if (txOutcome == Outcome.FAILURE) {
            return Optional.of(ScopeCompletenessEvaluator.result(
                invariant, context, scope, boundary,
                EvaluationStatus.NOT_EVALUATED,
                EvaluationReasonCode.SCOPE_NOT_APPLICABLE,
                "Transaction '" + transactionId.get() + "' did not commit (outcome=FAILURE)",
                List.of(eventId), List.of(), Set.of()
            ));
        }
        return Optional.empty();
    }

    static String requireNonBlank(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value;
    }
}
