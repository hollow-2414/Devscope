package io.devscope.invariants.families;

import io.devscope.api.evidence.EventType;
import io.devscope.api.invariant.EvaluationBoundary;
import io.devscope.api.invariant.EvaluationReasonCode;
import io.devscope.api.invariant.EvaluationStatus;
import io.devscope.api.invariant.EvidenceRequirements;
import io.devscope.api.invariant.Invariant;
import io.devscope.api.invariant.InvariantEvaluationContext;
import io.devscope.api.invariant.InvariantEvaluationResult;
import io.devscope.api.invariant.InvariantMetadata;
import io.devscope.api.invariant.ScopeIdentity;
import io.devscope.api.invariant.StateTransitionView;
import io.devscope.invariants.completeness.ScopeCompletenessEvaluator;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Evaluates each {@code DOMAIN_STATE_CHANGE} transition for a configured {@code entityType}
 * against an allowed transition set and explicit per-occurrence exceptions.
 */
public final class StateTransitionInvariant implements Invariant {

    public record TransitionPair(String fromState, String toState) {
        public TransitionPair {
            FamilySupport.requireNonBlank(fromState, "fromState");
            FamilySupport.requireNonBlank(toState, "toState");
        }
    }

    private final String id;
    private final String version;
    private final String description;
    private final InvariantMetadata metadata;
    private final EvidenceRequirements requirements;
    private final String entityType;
    private final Set<TransitionPair> allowedTransitions;
    private final Set<String> allowedInitialStates;
    private final Set<String> allowedExceptions;
    private final boolean allowUnknownPreviousState;
    private final EvaluationBoundary boundary;

    private StateTransitionInvariant(Builder builder) {
        this.id = FamilySupport.requireNonBlank(builder.id, "id");
        this.version = FamilySupport.requireNonBlank(builder.version, "version");
        this.description = FamilySupport.requireNonBlank(builder.description, "description");
        this.metadata = Objects.requireNonNull(builder.metadata, "metadata must not be null");
        this.entityType = FamilySupport.requireNonBlank(builder.entityType, "entityType");
        this.allowedTransitions = Set.copyOf(builder.allowedTransitions);
        this.allowedInitialStates = Set.copyOf(builder.allowedInitialStates);
        this.allowedExceptions = Set.copyOf(builder.allowedExceptions);
        this.allowUnknownPreviousState = builder.allowUnknownPreviousState;
        this.boundary = Objects.requireNonNull(builder.boundary, "boundary must not be null");
        this.requirements = EvidenceRequirements.builder()
            .requiredEventType(EventType.DOMAIN_STATE_CHANGE)
            .requireTransactionOutcomeKnown(boundary == EvaluationBoundary.TRANSACTION_COMMIT)
            .requireNoRelevantEvidenceLoss(true)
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

        List<StateTransitionView> matching = context.stateHistory().transitions().stream()
            .filter(t -> t.entityType().map(entityType::equals).orElse(false))
            .toList();

        if (matching.isEmpty()) {
            return List.of(ScopeCompletenessEvaluator.result(
                this, context, ScopeIdentity.bundleScope(boundary), boundary,
                EvaluationStatus.NOT_EVALUATED,
                EvaluationReasonCode.SCOPE_NOT_APPLICABLE,
                "No state transitions observed for entityType '" + entityType + "'",
                List.of(), List.of(), Set.of()
            ));
        }

        List<InvariantEvaluationResult> results = new ArrayList<>(matching.size());
        for (StateTransitionView t : matching) {
            ScopeIdentity scope = new ScopeIdentity(
                t.entityType(), t.entityId(), t.traceId(), t.transactionId(), boundary
            );

            Optional<InvariantEvaluationResult> txCheck = FamilySupport.checkTransactionBoundary(
                this, context, boundary, scope, t.transactionId(), t.transactionOutcome(), t.sourceEventId()
            );
            if (txCheck.isPresent()) {
                results.add(txCheck.get());
                continue;
            }

            boolean hasException = t.exceptionFlags().stream().anyMatch(allowedExceptions::contains);
            if (hasException) {
                results.add(ScopeCompletenessEvaluator.result(
                    this, context, scope, boundary,
                    EvaluationStatus.NOT_EVALUATED,
                    EvaluationReasonCode.EXPLICIT_EXCEPTION,
                    "Explicit exception applies to transition '" + t.sourceEventId() + "'",
                    List.of(t.sourceEventId()), List.of(), Set.of()
                ));
                continue;
            }

            if (t.newState().isEmpty()) {
                results.add(ScopeCompletenessEvaluator.result(
                    this, context, scope, boundary,
                    EvaluationStatus.INCONCLUSIVE,
                    EvaluationReasonCode.MISSING_REQUIRED_EVIDENCE,
                    "Missing newState on transition '" + t.sourceEventId() + "'",
                    List.of(), List.of(), Set.of("state.newState")
                ));
                continue;
            }

            String to = t.newState().get();
            if (t.previousState().isEmpty()) {
                if (!allowUnknownPreviousState) {
                    results.add(ScopeCompletenessEvaluator.result(
                        this, context, scope, boundary,
                        EvaluationStatus.INCONCLUSIVE,
                        EvaluationReasonCode.MISSING_REQUIRED_EVIDENCE,
                        "Unknown previousState on transition '" + t.sourceEventId() + "'",
                        List.of(), List.of(), Set.of("state.previousState")
                    ));
                } else if (allowedInitialStates.contains(to)) {
                    results.add(ScopeCompletenessEvaluator.result(
                        this, context, scope, boundary,
                        EvaluationStatus.SATISFIED,
                        EvaluationReasonCode.PREDICATE_SATISFIED,
                        "Initial state '" + to + "' is permitted",
                        List.of(t.sourceEventId()), List.of(), Set.of()
                    ));
                } else {
                    results.add(ScopeCompletenessEvaluator.result(
                        this, context, scope, boundary,
                        EvaluationStatus.VIOLATED,
                        EvaluationReasonCode.PREDICATE_VIOLATED,
                        "State '" + to + "' is not a permitted initial state",
                        List.of(t.sourceEventId()), List.of(), Set.of()
                    ));
                }
                continue;
            }

            String from = t.previousState().get();
            TransitionPair pair = new TransitionPair(from, to);
            if (allowedTransitions.contains(pair)) {
                results.add(ScopeCompletenessEvaluator.result(
                    this, context, scope, boundary,
                    EvaluationStatus.SATISFIED,
                    EvaluationReasonCode.PREDICATE_SATISFIED,
                    "Transition " + from + " -> " + to + " is permitted",
                    List.of(t.sourceEventId()), List.of(), Set.of()
                ));
            } else {
                results.add(ScopeCompletenessEvaluator.result(
                    this, context, scope, boundary,
                    EvaluationStatus.VIOLATED,
                    EvaluationReasonCode.PREDICATE_VIOLATED,
                    "Transition " + from + " -> " + to + " is not permitted",
                    List.of(t.sourceEventId()), List.of(), Set.of()
                ));
            }
        }
        return List.copyOf(results);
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
        private Set<TransitionPair> allowedTransitions = Set.of();
        private Set<String> allowedInitialStates = Set.of();
        private Set<String> allowedExceptions = Set.of();
        private boolean allowUnknownPreviousState;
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

        public Builder allowedTransitions(Set<TransitionPair> allowedTransitions) {
            this.allowedTransitions = Set.copyOf(allowedTransitions);
            return this;
        }

        public Builder allowedInitialStates(Set<String> allowedInitialStates) {
            this.allowedInitialStates = Set.copyOf(allowedInitialStates);
            return this;
        }

        public Builder allowedExceptions(Set<String> allowedExceptions) {
            this.allowedExceptions = Set.copyOf(allowedExceptions);
            return this;
        }

        public Builder allowUnknownPreviousState(boolean allowUnknownPreviousState) {
            this.allowUnknownPreviousState = allowUnknownPreviousState;
            return this;
        }

        public Builder boundary(EvaluationBoundary boundary) {
            this.boundary = boundary;
            return this;
        }

        public StateTransitionInvariant build() {
            return new StateTransitionInvariant(this);
        }
    }
}
