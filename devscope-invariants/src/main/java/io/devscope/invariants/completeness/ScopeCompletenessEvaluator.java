package io.devscope.invariants.completeness;

import io.devscope.api.evidence.EventType;
import io.devscope.api.invariant.CompletenessView;
import io.devscope.api.invariant.EvaluationBoundary;
import io.devscope.api.invariant.EvaluationReasonCode;
import io.devscope.api.invariant.EvaluationStatus;
import io.devscope.api.invariant.EvidenceRequirements;
import io.devscope.api.invariant.EvidenceSummaryView;
import io.devscope.api.invariant.Invariant;
import io.devscope.api.invariant.InvariantEvaluationContext;
import io.devscope.api.invariant.InvariantEvaluationResult;
import io.devscope.api.invariant.ScopeIdentity;
import io.devscope.invariants.context.BundleEvaluationContext;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * Deterministic scope-aware completeness gate. Never assumes bundle-level loss or sampling
 * is harmless without explicit proof.
 */
public final class ScopeCompletenessEvaluator {

    private ScopeCompletenessEvaluator() {
    }

    /**
     * Checks environment, bundle-level contradictions, and global/unknown-scope completeness
     * preconditions before an invariant runs. Returns {@link Optional#empty()} when evaluation
     * may proceed.
     */
    public static Optional<InvariantEvaluationResult> preflightCheck(
        Invariant invariant,
        InvariantEvaluationContext context,
        EvaluationBoundary boundary
    ) {
        if (!invariant.metadata().allowedEnvironments().contains(context.environment())) {
            return Optional.of(result(
                invariant, context, ScopeIdentity.bundleScope(boundary), boundary,
                EvaluationStatus.NOT_EVALUATED,
                EvaluationReasonCode.ENVIRONMENT_RESTRICTED,
                "Invariant is not permitted in environment " + context.environment(),
                List.of(), List.of(), Set.of()
            ));
        }

        if (context instanceof BundleEvaluationContext bundleCtx
            && !bundleCtx.contradictoryTransactionIds().isEmpty()) {
            String firstTx = bundleCtx.contradictoryTransactionIds().iterator().next();
            List<String> txEvents = context.eventsByTransactionId(firstTx).stream()
                .map(EvidenceSummaryView::eventId)
                .toList();
            return Optional.of(result(
                invariant, context,
                new ScopeIdentity(Optional.empty(), Optional.empty(), Optional.empty(), Optional.of(firstTx), boundary),
                boundary,
                EvaluationStatus.CONTRADICTORY,
                EvaluationReasonCode.CONTRADICTORY_TRANSACTION_OUTCOME,
                "Transaction '" + firstTx + "' has both commit and rollback/failure outcomes",
                List.of(), txEvents, Set.of()
            ));
        }

        EvidenceRequirements req = invariant.requirements();
        CompletenessView comp = context.completeness();

        if (!comp.missingSources().isEmpty()) {
            return Optional.of(result(
                invariant, context, ScopeIdentity.bundleScope(boundary), boundary,
                EvaluationStatus.INCONCLUSIVE,
                EvaluationReasonCode.MISSING_REQUIRED_EVIDENCE,
                "Missing expected evidence sources: " + comp.missingSources(),
                List.of(), List.of(), comp.missingSources()
            ));
        }

        if (req.requireNoRelevantEvidenceLoss() && (comp.hasAnyLossOrOverflow() || comp.unsupportedEventCount() > 0)) {
            return Optional.of(result(
                invariant, context, ScopeIdentity.bundleScope(boundary), boundary,
                EvaluationStatus.INCONCLUSIVE,
                EvaluationReasonCode.EVIDENCE_LOSS,
                "Bundle reports dropped/overflowed/unsupported evidence whose scope may affect evaluation",
                List.of(), List.of(), Set.of("evidence.loss.unscoped")
            ));
        }

        if (req.requireNoRelevantEvidenceLoss() && comp.samplingApplied()) {
            return Optional.of(result(
                invariant, context, ScopeIdentity.bundleScope(boundary), boundary,
                EvaluationStatus.INCONCLUSIVE,
                EvaluationReasonCode.SAMPLING_AFFECTS_REQUIREMENTS,
                "Sampling was applied and Stage 1 completeness cannot guarantee full scope retention",
                List.of(), List.of(), Set.of("evidence.sampling")
            ));
        }

        if (req.requireCompletePopulation() && !comp.stateSnapshotComplete()) {
            return Optional.of(result(
                invariant, context, ScopeIdentity.bundleScope(boundary), boundary,
                EvaluationStatus.INCONCLUSIVE,
                EvaluationReasonCode.POPULATION_INCOMPLETE,
                "Bundle stateSnapshotComplete is false; population completeness cannot be established",
                List.of(), List.of(), Set.of("population.snapshot")
            ));
        }

        if (req.requireCompleteCorrelation() && !comp.correlationKnown()) {
            return Optional.of(result(
                invariant, context, ScopeIdentity.bundleScope(boundary), boundary,
                EvaluationStatus.INCONCLUSIVE,
                EvaluationReasonCode.MISSING_REQUIRED_EVIDENCE,
                "Bundle correlationKnown is false; required correlation cannot be established",
                List.of(), List.of(), Set.of("evidence.correlation")
            ));
        }

        Set<String> missingEventTypes = new TreeSet<>();
        for (EventType requiredType : req.requiredEventTypes()) {
            if (context.eventsOfType(requiredType).isEmpty()) {
                missingEventTypes.add("eventType:" + requiredType.name());
            }
        }
        if (!missingEventTypes.isEmpty()) {
            return Optional.of(result(
                invariant, context, ScopeIdentity.bundleScope(boundary), boundary,
                EvaluationStatus.NOT_EVALUATED,
                EvaluationReasonCode.SCOPE_NOT_APPLICABLE,
                "No matching events observed for required event types: " + missingEventTypes,
                List.of(), List.of(), missingEventTypes
            ));
        }

        return Optional.empty();
    }

    public static InvariantEvaluationResult result(
        Invariant invariant,
        InvariantEvaluationContext context,
        ScopeIdentity scope,
        EvaluationBoundary boundary,
        EvaluationStatus status,
        EvaluationReasonCode reasonCode,
        String explanation,
        List<String> supportingEventIds,
        List<String> contradictingEventIds,
        Set<String> missingEvidence
    ) {
        return new InvariantEvaluationResult(
            context.nextEvaluationId(),
            invariant.id(),
            invariant.version(),
            context.evaluationTime(),
            scope,
            boundary,
            status,
            reasonCode,
            explanation,
            supportingEventIds,
            contradictingEventIds,
            missingEvidence,
            0L
        );
    }
}
