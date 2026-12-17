package io.devscope.invariants.families;

import io.devscope.api.evidence.EventType;
import io.devscope.api.evidence.Outcome;
import io.devscope.api.invariant.ConsistencyModel;
import io.devscope.api.invariant.EvaluationBoundary;
import io.devscope.api.invariant.EvaluationReasonCode;
import io.devscope.api.invariant.EvaluationStatus;
import io.devscope.api.invariant.EvidenceRequirements;
import io.devscope.api.invariant.EvidenceSummaryView;
import io.devscope.api.invariant.GraceWindowBasis;
import io.devscope.api.invariant.GraceWindowPolicy;
import io.devscope.api.invariant.Invariant;
import io.devscope.api.invariant.InvariantEvaluationContext;
import io.devscope.api.invariant.InvariantEvaluationResult;
import io.devscope.api.invariant.InvariantMetadata;
import io.devscope.api.invariant.ScopeIdentity;
import io.devscope.api.invariant.StateTransitionView;
import io.devscope.invariants.completeness.ScopeCompletenessEvaluator;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Verifies consistency between an emitted event (e.g., {@code MESSAGE_PUBLISH}) and correlated
 * {@code DOMAIN_STATE_CHANGE} transitions without conflating association, operation identity,
 * or causal ordering. Never matches by {@code traceId} alone.
 */
public final class EventStateConsistencyInvariant implements Invariant {

    private final String id;
    private final String version;
    private final String description;
    private final InvariantMetadata metadata;
    private final EvidenceRequirements requirements;
    private final EventType emittedEventType;
    private final Outcome expectedEventOutcome;
    private final String entityType;
    private final String expectedState;
    private final EvaluationBoundary boundary;

    private EventStateConsistencyInvariant(Builder builder) {
        this.id = FamilySupport.requireNonBlank(builder.id, "id");
        this.version = FamilySupport.requireNonBlank(builder.version, "version");
        this.description = FamilySupport.requireNonBlank(builder.description, "description");
        this.metadata = Objects.requireNonNull(builder.metadata, "metadata must not be null");
        this.emittedEventType = Objects.requireNonNull(builder.emittedEventType, "emittedEventType must not be null");
        this.expectedEventOutcome = Objects.requireNonNull(builder.expectedEventOutcome, "expectedEventOutcome must not be null");
        this.entityType = FamilySupport.requireNonBlank(builder.entityType, "entityType");
        this.expectedState = FamilySupport.requireNonBlank(builder.expectedState, "expectedState");
        this.boundary = Objects.requireNonNull(builder.boundary, "boundary must not be null");
        this.requirements = EvidenceRequirements.builder()
            .requiredEventType(emittedEventType)
            .requireTransactionOutcomeKnown(boundary == EvaluationBoundary.TRANSACTION_COMMIT)
            .requireCompleteCorrelation(true)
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

        List<EvidenceSummaryView> emittedEvents = context.eventsOfType(emittedEventType).stream()
            .filter(e -> e.outcome() == expectedEventOutcome)
            .toList();

        if (emittedEvents.isEmpty()) {
            return List.of(ScopeCompletenessEvaluator.result(
                this, context, ScopeIdentity.bundleScope(boundary), boundary,
                EvaluationStatus.NOT_EVALUATED,
                EvaluationReasonCode.SCOPE_NOT_APPLICABLE,
                "No emitted events of type " + emittedEventType + " with outcome " + expectedEventOutcome,
                List.of(), List.of(), Set.of()
            ));
        }

        List<InvariantEvaluationResult> results = new ArrayList<>(emittedEvents.size());
        for (EvidenceSummaryView emitted : emittedEvents) {
            results.add(evaluateEmittedEvent(context, emitted));
        }
        return List.copyOf(results);
    }

    private InvariantEvaluationResult evaluateEmittedEvent(
        InvariantEvaluationContext context,
        EvidenceSummaryView emitted
    ) {
        ScopeIdentity scope = new ScopeIdentity(
            emitted.entityType(), emitted.entityId(), emitted.traceId(), emitted.transactionId(), boundary
        );

        Optional<InvariantEvaluationResult> txCheck = FamilySupport.checkTransactionBoundary(
            this, context, boundary, scope, emitted.transactionId(),
            emitted.transactionId().map(context::transactionOutcome).orElse(Outcome.UNKNOWN),
            emitted.eventId()
        );
        if (txCheck.isPresent()) {
            return txCheck.get();
        }

        if (metadata.consistencyModel() == ConsistencyModel.EVENTUALLY_CONSISTENT
            && metadata.graceWindowPolicy().isPresent()) {
            GraceWindowPolicy policy = metadata.graceWindowPolicy().get();
            Optional<Instant> refTime = resolveReferenceTime(emitted, policy.basis());
            if (refTime.isEmpty()) {
                return ScopeCompletenessEvaluator.result(
                    this, context, scope, boundary,
                    EvaluationStatus.INCONCLUSIVE,
                    EvaluationReasonCode.MISSING_REQUIRED_EVIDENCE,
                    "Missing reference timestamp for grace-window basis " + policy.basis(),
                    List.of(), List.of(), Set.of("timing." + policy.basis().name())
                );
            }
            Duration elapsed = Duration.between(refTime.get(), context.evaluationTime());
            if (elapsed.compareTo(policy.duration()) < 0) {
                return ScopeCompletenessEvaluator.result(
                    this, context, scope, boundary,
                    EvaluationStatus.NOT_EVALUATED,
                    EvaluationReasonCode.WITHIN_GRACE_WINDOW,
                    "Event '" + emitted.eventId() + "' is within the eventual-consistency grace window",
                    List.of(emitted.eventId()), List.of(), Set.of()
                );
            }
        }

        List<StateTransitionView> correlated = context.correlation().findStateTransitionsForEvent(emitted.eventId())
            .stream()
            .filter(t -> t.entityType().map(entityType::equals).orElse(false))
            .toList();

        // Check conflicting identifiers on correlated state transitions
        for (StateTransitionView t : correlated) {
            if (emitted.entityId().isPresent() && t.entityId().isPresent()
                && !emitted.entityId().get().equals(t.entityId().get())) {
                return ScopeCompletenessEvaluator.result(
                    this, context, scope, boundary,
                    EvaluationStatus.CONTRADICTORY,
                    EvaluationReasonCode.CONTRADICTORY_CORRELATION,
                    "Correlated state transition '" + t.sourceEventId() + "' has conflicting entityId",
                    List.of(), List.of(emitted.eventId(), t.sourceEventId()), Set.of()
                );
            }
            if (emitted.correlationId().isPresent() && t.correlationId().isPresent()
                && !emitted.correlationId().get().equals(t.correlationId().get())) {
                return ScopeCompletenessEvaluator.result(
                    this, context, scope, boundary,
                    EvaluationStatus.CONTRADICTORY,
                    EvaluationReasonCode.CONTRADICTORY_CORRELATION,
                    "Correlated state transition '" + t.sourceEventId() + "' has conflicting correlationId",
                    List.of(), List.of(emitted.eventId(), t.sourceEventId()), Set.of()
                );
            }
        }

        // Operation identity check: require explicit entityId match when emitted event specifies entityId
        if (emitted.entityId().isEmpty()) {
            Set<String> distinctEntities = new LinkedHashSet<>();
            for (StateTransitionView t : correlated) {
                t.entityId().ifPresent(distinctEntities::add);
            }
            if (distinctEntities.size() > 1 || correlated.isEmpty()) {
                return ScopeCompletenessEvaluator.result(
                    this, context, scope, boundary,
                    EvaluationStatus.INCONCLUSIVE,
                    EvaluationReasonCode.AMBIGUOUS_CORRELATION,
                    "Emitted event '" + emitted.eventId() + "' lacks entityId to disambiguate business operation",
                    List.of(), List.of(), Set.of("execution.entityId")
                );
            }
        }

        if (correlated.isEmpty()) {
            return ScopeCompletenessEvaluator.result(
                this, context, scope, boundary,
                EvaluationStatus.VIOLATED,
                EvaluationReasonCode.PREDICATE_VIOLATED,
                "Emitted event '" + emitted.eventId() + "' has no matching '" + expectedState + "' state change",
                List.of(emitted.eventId()), List.of(), Set.of()
            );
        }

        Set<String> observedStates = new LinkedHashSet<>();
        List<String> supporting = new ArrayList<>();
        supporting.add(emitted.eventId());
        for (StateTransitionView t : correlated) {
            if (t.newState().isEmpty()) {
                return ScopeCompletenessEvaluator.result(
                    this, context, scope, boundary,
                    EvaluationStatus.INCONCLUSIVE,
                    EvaluationReasonCode.MISSING_REQUIRED_EVIDENCE,
                    "Correlated transition '" + t.sourceEventId() + "' is missing newState",
                    List.of(), List.of(), Set.of("state.newState")
                );
            }
            observedStates.add(t.newState().get());
            supporting.add(t.sourceEventId());
        }

        if (observedStates.size() > 1) {
            return ScopeCompletenessEvaluator.result(
                this, context, scope, boundary,
                EvaluationStatus.CONTRADICTORY,
                EvaluationReasonCode.CONTRADICTORY_STATE_HISTORY,
                "Multiple incompatible correlated states observed for event '" + emitted.eventId() + "': " + observedStates,
                List.of(), supporting, Set.of()
            );
        }

        String actualState = observedStates.iterator().next();
        if (expectedState.equals(actualState)) {
            return ScopeCompletenessEvaluator.result(
                this, context, scope, boundary,
                EvaluationStatus.SATISFIED,
                EvaluationReasonCode.PREDICATE_SATISFIED,
                "Emitted event '" + emitted.eventId() + "' agrees with state '" + actualState + "'",
                supporting, List.of(), Set.of()
            );
        }

        return ScopeCompletenessEvaluator.result(
            this, context, scope, boundary,
            EvaluationStatus.VIOLATED,
            EvaluationReasonCode.PREDICATE_VIOLATED,
            "Emitted event '" + emitted.eventId() + "' expected state '" + expectedState
                + "' but observed '" + actualState + "'",
            supporting, List.of(), Set.of()
        );
    }

    private static Optional<Instant> resolveReferenceTime(EvidenceSummaryView event, GraceWindowBasis basis) {
        return switch (basis) {
            case EVENT_TIME -> event.sourceTimestamp();
            case OBSERVED_TIME, TRANSACTION_COMMIT_TIME -> Optional.of(event.observedAt());
        };
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private String id;
        private String version;
        private String description;
        private InvariantMetadata metadata;
        private EventType emittedEventType;
        private Outcome expectedEventOutcome = Outcome.SUCCESS;
        private String entityType;
        private String expectedState;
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

        public Builder emittedEventType(EventType emittedEventType) {
            this.emittedEventType = emittedEventType;
            return this;
        }

        public Builder expectedEventOutcome(Outcome expectedEventOutcome) {
            this.expectedEventOutcome = expectedEventOutcome;
            return this;
        }

        public Builder entityType(String entityType) {
            this.entityType = entityType;
            return this;
        }

        public Builder expectedState(String expectedState) {
            this.expectedState = expectedState;
            return this;
        }

        public Builder boundary(EvaluationBoundary boundary) {
            this.boundary = boundary;
            return this;
        }

        public EventStateConsistencyInvariant build() {
            return new EventStateConsistencyInvariant(this);
        }
    }
}
