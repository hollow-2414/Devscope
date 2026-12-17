package io.devscope.invariants.families;

import io.devscope.api.evidence.EventType;
import io.devscope.api.evidence.Outcome;
import io.devscope.api.invariant.EvaluationBoundary;
import io.devscope.api.invariant.EvaluationReasonCode;
import io.devscope.api.invariant.EvaluationStatus;
import io.devscope.api.invariant.EvidenceRequirements;
import io.devscope.api.invariant.Invariant;
import io.devscope.api.invariant.InvariantEvaluationContext;
import io.devscope.api.invariant.InvariantEvaluationResult;
import io.devscope.api.invariant.InvariantMetadata;
import io.devscope.api.invariant.OrderingRelation;
import io.devscope.api.invariant.ScopeIdentity;
import io.devscope.api.invariant.StateTransitionView;
import io.devscope.invariants.completeness.ScopeCompletenessEvaluator;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Evaluates each target state occurrence independently, verifying that at least one valid
 * predecessor state occurred causally/sequentially <em>before</em> the target occurrence.
 * Predecessors occurring after a target never satisfy it.
 */
public final class RequiredPredecessorInvariant implements Invariant {

    private final String id;
    private final String version;
    private final String description;
    private final InvariantMetadata metadata;
    private final EvidenceRequirements requirements;
    private final String entityType;
    private final String targetState;
    private final String requiredPredecessorState;
    private final Set<String> allowedExceptions;
    private final EvaluationBoundary boundary;

    private RequiredPredecessorInvariant(Builder builder) {
        this.id = FamilySupport.requireNonBlank(builder.id, "id");
        this.version = FamilySupport.requireNonBlank(builder.version, "version");
        this.description = FamilySupport.requireNonBlank(builder.description, "description");
        this.metadata = Objects.requireNonNull(builder.metadata, "metadata must not be null");
        this.entityType = FamilySupport.requireNonBlank(builder.entityType, "entityType");
        this.targetState = FamilySupport.requireNonBlank(builder.targetState, "targetState");
        this.requiredPredecessorState = FamilySupport.requireNonBlank(builder.requiredPredecessorState, "requiredPredecessorState");
        this.allowedExceptions = Set.copyOf(builder.allowedExceptions);
        this.boundary = Objects.requireNonNull(builder.boundary, "boundary must not be null");
        this.requirements = EvidenceRequirements.builder()
            .requiredEventType(EventType.DOMAIN_STATE_CHANGE)
            .requireTransactionOutcomeKnown(boundary == EvaluationBoundary.TRANSACTION_COMMIT)
            .requireNoRelevantEvidenceLoss(true)
            .requireCausalOrder(true)
            .build();
    }

    @Override
    public String id() {
        return id;
    }

    @Override
    public String version() {
        return version;
    }

    @Override
    public String description() {
        return description;
    }

    @Override
    public InvariantMetadata metadata() {
        return metadata;
    }

    @Override
    public EvidenceRequirements requirements() {
        return requirements;
    }

    @Override
    public List<InvariantEvaluationResult> evaluate(InvariantEvaluationContext context) {
        Optional<InvariantEvaluationResult> preflight = ScopeCompletenessEvaluator.preflightCheck(this, context, boundary);
        if (preflight.isPresent()) {
            return List.of(preflight.get());
        }

        List<StateTransitionView> targets = context.stateHistory().transitions().stream()
            .filter(t -> t.entityType().map(entityType::equals).orElse(false))
            .filter(t -> t.newState().map(targetState::equals).orElse(false))
            .toList();

        if (targets.isEmpty()) {
            return List.of(ScopeCompletenessEvaluator.result(
                this, context, ScopeIdentity.bundleScope(boundary), boundary,
                EvaluationStatus.NOT_EVALUATED,
                EvaluationReasonCode.SCOPE_NOT_APPLICABLE,
                "No target state '" + targetState + "' observed for entityType '" + entityType + "'",
                List.of(), List.of(), Set.of()
            ));
        }

        List<InvariantEvaluationResult> results = new ArrayList<>(targets.size());
        for (StateTransitionView target : targets) {
            ScopeIdentity scope = new ScopeIdentity(
                target.entityType(), target.entityId(), target.traceId(), target.transactionId(), boundary
            );

            Optional<InvariantEvaluationResult> txCheck = FamilySupport.checkTransactionBoundary(
                this, context, boundary, scope, target.transactionId(), target.transactionOutcome(), target.sourceEventId()
            );
            if (txCheck.isPresent()) {
                results.add(txCheck.get());
                continue;
            }

            if (target.exceptionFlags().stream().anyMatch(allowedExceptions::contains)) {
                results.add(ScopeCompletenessEvaluator.result(
                    this, context, scope, boundary,
                    EvaluationStatus.NOT_EVALUATED,
                    EvaluationReasonCode.EXPLICIT_EXCEPTION,
                    "Explicit exception applies to target occurrence '" + target.sourceEventId() + "'",
                    List.of(target.sourceEventId()), List.of(), Set.of()
                ));
                continue;
            }

            if (target.entityId().isEmpty()) {
                results.add(ScopeCompletenessEvaluator.result(
                    this, context, scope, boundary,
                    EvaluationStatus.INCONCLUSIVE,
                    EvaluationReasonCode.MISSING_REQUIRED_EVIDENCE,
                    "Target occurrence '" + target.sourceEventId() + "' is missing entityId",
                    List.of(), List.of(), Set.of("execution.entityId")
                ));
                continue;
            }

            String entityId = target.entityId().get();
            List<StateTransitionView> entityHistory = context.stateHistory().transitionsForEntity(entityType, entityId);
            results.add(evaluateSingleTarget(context, scope, target, entityHistory));
        }
        return List.copyOf(results);
    }

    private InvariantEvaluationResult evaluateSingleTarget(
        InvariantEvaluationContext context,
        ScopeIdentity scope,
        StateTransitionView target,
        List<StateTransitionView> entityHistory
    ) {
        if (context.ordering().hasContradiction()) {
            return ScopeCompletenessEvaluator.result(
                this, context, scope, boundary,
                EvaluationStatus.CONTRADICTORY,
                EvaluationReasonCode.CONTRADICTORY_STATE_HISTORY,
                "Contradictory causal or local sequence ordering detected in evidence",
                List.of(), List.of(target.sourceEventId()), Set.of()
            );
        }

        List<StateTransitionView> predecessorCandidates = entityHistory.stream()
            .filter(c -> !c.sourceEventId().equals(target.sourceEventId()))
            .filter(c -> c.newState().map(requiredPredecessorState::equals).orElse(false))
            .filter(c -> boundary != EvaluationBoundary.TRANSACTION_COMMIT || c.transactionOutcome() == Outcome.SUCCESS)
            .toList();

        boolean sawAmbiguous = false;
        for (StateTransitionView candidate : predecessorCandidates) {
            OrderingRelation rel = context.ordering().compare(candidate.sourceEventId(), target.sourceEventId());
            switch (rel) {
                case CONTRADICTORY -> {
                    return ScopeCompletenessEvaluator.result(
                        this, context, scope, boundary,
                        EvaluationStatus.CONTRADICTORY,
                        EvaluationReasonCode.CONTRADICTORY_STATE_HISTORY,
                        "Contradictory ordering between predecessor '" + candidate.sourceEventId()
                            + "' and target '" + target.sourceEventId() + "'",
                        List.of(), List.of(candidate.sourceEventId(), target.sourceEventId()), Set.of()
                    );
                }
                case KNOWN_CAUSAL_BEFORE, KNOWN_LOCAL_SEQUENCE_BEFORE -> {
                    return ScopeCompletenessEvaluator.result(
                        this, context, scope, boundary,
                        EvaluationStatus.SATISFIED,
                        EvaluationReasonCode.PREDICATE_SATISFIED,
                        "Required predecessor '" + requiredPredecessorState + "' preceded target '"
                            + targetState + "'",
                        List.of(candidate.sourceEventId(), target.sourceEventId()), List.of(), Set.of()
                    );
                }
                case AMBIGUOUS, PARTIAL_UNORDERED -> sawAmbiguous = true;
                case KNOWN_CAUSAL_AFTER, KNOWN_LOCAL_SEQUENCE_AFTER -> {
                    // A predecessor occurring AFTER the target never satisfies it.
                }
            }
        }

        if (sawAmbiguous) {
            return ScopeCompletenessEvaluator.result(
                this, context, scope, boundary,
                EvaluationStatus.INCONCLUSIVE,
                EvaluationReasonCode.CAUSAL_ORDER_AMBIGUOUS,
                "Candidate predecessor '" + requiredPredecessorState
                    + "' exists, but ordering relative to target '" + target.sourceEventId() + "' is ambiguous",
                List.of(), List.of(), Set.of("ordering.causalOrLocalSequence")
            );
        }

        boolean historyHasMissingFields = entityHistory.stream().anyMatch(t -> !t.missingFields().isEmpty());
        if (historyHasMissingFields) {
            return ScopeCompletenessEvaluator.result(
                this, context, scope, boundary,
                EvaluationStatus.INCONCLUSIVE,
                EvaluationReasonCode.MISSING_REQUIRED_EVIDENCE,
                "Entity state history has missing/redacted fields; absent predecessor cannot be proven",
                List.of(), List.of(), Set.of("state.history")
            );
        }

        return ScopeCompletenessEvaluator.result(
            this, context, scope, boundary,
            EvaluationStatus.VIOLATED,
            EvaluationReasonCode.PREDICATE_VIOLATED,
            "Target state '" + targetState + "' occurred without a preceding '"
                + requiredPredecessorState + "' state",
            List.of(target.sourceEventId()), List.of(), Set.of()
        );
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private String id;
        private String version;
        private String description;
        private InvariantMetadata metadata;
        private String entityType;
        private String targetState;
        private String requiredPredecessorState;
        private Set<String> allowedExceptions = Set.of();
        private EvaluationBoundary boundary = EvaluationBoundary.IMMEDIATE_EVENT;

        private Builder() {
        }

        public Builder id(String id) {
            this.id = id;
            return this;
        }

        public Builder version(String version) {
            this.version = version;
            return this;
        }

        public Builder description(String description) {
            this.description = description;
            return this;
        }

        public Builder metadata(InvariantMetadata metadata) {
            this.metadata = metadata;
            return this;
        }

        public Builder entityType(String entityType) {
            this.entityType = entityType;
            return this;
        }

        public Builder targetState(String targetState) {
            this.targetState = targetState;
            return this;
        }

        public Builder requiredPredecessorState(String requiredPredecessorState) {
            this.requiredPredecessorState = requiredPredecessorState;
            return this;
        }

        public Builder allowedExceptions(Set<String> allowedExceptions) {
            this.allowedExceptions = Set.copyOf(allowedExceptions);
            return this;
        }

        public Builder boundary(EvaluationBoundary boundary) {
            this.boundary = boundary;
            return this;
        }

        public RequiredPredecessorInvariant build() {
            return new RequiredPredecessorInvariant(this);
        }
    }
}
