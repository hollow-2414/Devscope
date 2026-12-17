package io.devscope.invariants.families;

import io.devscope.api.evidence.EventType;
import io.devscope.api.evidence.Outcome;
import io.devscope.api.invariant.EvaluationBoundary;
import io.devscope.api.invariant.EvaluationReasonCode;
import io.devscope.api.invariant.EvaluationStatus;
import io.devscope.api.invariant.EvidenceRequirements;
import io.devscope.api.invariant.EvidenceSummaryView;
import io.devscope.api.invariant.Invariant;
import io.devscope.api.invariant.InvariantEvaluationContext;
import io.devscope.api.invariant.InvariantEvaluationResult;
import io.devscope.api.invariant.InvariantMetadata;
import io.devscope.api.invariant.ScopeIdentity;
import io.devscope.api.invariant.StateTransitionView;
import io.devscope.invariants.completeness.ScopeCompletenessEvaluator;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Verifies that for a given uniqueness key within a complete population scope, at most one
 * distinct active owner exists. Never claims global uniqueness from partial evidence.
 */
public final class UniquenessInvariant implements Invariant {

    private final String id;
    private final String version;
    private final String description;
    private final InvariantMetadata metadata;
    private final EvidenceRequirements requirements;
    private final String entityType;
    private final String uniquenessKeyAttribute;
    private final String ownerAttribute;
    private final Set<String> activeStates;
    private final EvaluationBoundary boundary;

    private UniquenessInvariant(Builder builder) {
        this.id = FamilySupport.requireNonBlank(builder.id, "id");
        this.version = FamilySupport.requireNonBlank(builder.version, "version");
        this.description = FamilySupport.requireNonBlank(builder.description, "description");
        this.metadata = Objects.requireNonNull(builder.metadata, "metadata must not be null");
        this.entityType = FamilySupport.requireNonBlank(builder.entityType, "entityType");
        this.uniquenessKeyAttribute = FamilySupport.requireNonBlank(builder.uniquenessKeyAttribute, "uniquenessKeyAttribute");
        this.ownerAttribute = FamilySupport.requireNonBlank(builder.ownerAttribute, "ownerAttribute");
        this.activeStates = Set.copyOf(builder.activeStates);
        if (this.activeStates.isEmpty()) {
            throw new IllegalArgumentException("activeStates must not be empty");
        }
        this.boundary = Objects.requireNonNull(builder.boundary, "boundary must not be null");
        this.requirements = EvidenceRequirements.builder()
            .requiredEventType(EventType.DOMAIN_STATE_CHANGE)
            .requireTransactionOutcomeKnown(boundary == EvaluationBoundary.TRANSACTION_COMMIT)
            .requireNoRelevantEvidenceLoss(true)
            .requireCompletePopulation(true)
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

        // Require an explicit INVARIANT_BOUNDARY event establishing population scope completeness
        boolean hasBoundarySnapshot = context.eventsOfType(EventType.INVARIANT_BOUNDARY).stream()
            .anyMatch(e -> e.entityType().map(entityType::equals).orElse(true));
        if (!hasBoundarySnapshot) {
            return List.of(ScopeCompletenessEvaluator.result(
                this, context, ScopeIdentity.bundleScope(boundary), boundary,
                EvaluationStatus.INCONCLUSIVE,
                EvaluationReasonCode.POPULATION_INCOMPLETE,
                "Missing INVARIANT_BOUNDARY snapshot marker confirming complete population for '" + entityType + "'",
                List.of(), List.of(), Set.of("population.boundary")
            ));
        }

        List<StateTransitionView> transitions = context.stateHistory().transitions().stream()
            .filter(t -> t.entityType().map(entityType::equals).orElse(false))
            .toList();
        if (transitions.isEmpty()) {
            return List.of(ScopeCompletenessEvaluator.result(
                this, context, ScopeIdentity.bundleScope(boundary), boundary,
                EvaluationStatus.NOT_EVALUATED,
                EvaluationReasonCode.SCOPE_NOT_APPLICABLE,
                "No state transitions observed for entityType '" + entityType + "'",
                List.of(), List.of(), Set.of()
            ));
        }

        Map<String, List<StateTransitionView>> byKey = new LinkedHashMap<>();
        for (StateTransitionView t : transitions) {
            String key = t.scalarAttributes().get(uniquenessKeyAttribute);
            if (key == null || key.isBlank()) {
                return List.of(ScopeCompletenessEvaluator.result(
                    this, context, new ScopeIdentity(t.entityType(), t.entityId(), t.traceId(), t.transactionId(), boundary),
                    boundary,
                    EvaluationStatus.INCONCLUSIVE,
                    EvaluationReasonCode.MISSING_REQUIRED_EVIDENCE,
                    "Transition '" + t.sourceEventId() + "' is missing uniqueness key '" + uniquenessKeyAttribute + "'",
                    List.of(), List.of(), Set.of("attribute:" + uniquenessKeyAttribute)
                ));
            }
            byKey.computeIfAbsent(key, k -> new ArrayList<>()).add(t);
        }

        List<InvariantEvaluationResult> results = new ArrayList<>(byKey.size());
        for (Map.Entry<String, List<StateTransitionView>> entry : byKey.entrySet()) {
            results.add(evaluateKeyScope(context, entry.getKey(), entry.getValue()));
        }
        return List.copyOf(results);
    }

    private InvariantEvaluationResult evaluateKeyScope(
        InvariantEvaluationContext context,
        String uniquenessKey,
        List<StateTransitionView> scopedTransitions
    ) {
        ScopeIdentity scope = new ScopeIdentity(
            Optional.of(entityType), Optional.of(uniquenessKey), Optional.empty(), Optional.empty(), boundary
        );

        Set<String> distinctActiveOwners = new LinkedHashSet<>();
        List<String> activeEventIds = new ArrayList<>();
        List<String> allSupporting = new ArrayList<>();

        for (StateTransitionView t : scopedTransitions) {
            if (boundary == EvaluationBoundary.TRANSACTION_COMMIT) {
                if (t.transactionOutcome() == Outcome.UNKNOWN) {
                    return ScopeCompletenessEvaluator.result(
                        this, context, scope, boundary,
                        EvaluationStatus.INCONCLUSIVE,
                        EvaluationReasonCode.UNKNOWN_TRANSACTION_OUTCOME,
                        "Unknown transaction outcome for transition '" + t.sourceEventId() + "'",
                        List.of(), List.of(), Set.of("transaction.outcome")
                    );
                }
                if (t.transactionOutcome() == Outcome.FAILURE) {
                    continue;
                }
            }
            if (t.newState().isEmpty()) {
                return ScopeCompletenessEvaluator.result(
                    this, context, scope, boundary,
                    EvaluationStatus.INCONCLUSIVE,
                    EvaluationReasonCode.MISSING_REQUIRED_EVIDENCE,
                    "Missing newState on transition '" + t.sourceEventId() + "'",
                    List.of(), List.of(), Set.of("state.newState")
                );
            }
            allSupporting.add(t.sourceEventId());
            if (activeStates.contains(t.newState().get())) {
                String owner = Optional.ofNullable(t.scalarAttributes().get(ownerAttribute))
                    .or(t::entityId)
                    .orElse(null);
                if (owner == null || owner.isBlank()) {
                    return ScopeCompletenessEvaluator.result(
                        this, context, scope, boundary,
                        EvaluationStatus.INCONCLUSIVE,
                        EvaluationReasonCode.MISSING_REQUIRED_EVIDENCE,
                        "Active transition '" + t.sourceEventId() + "' is missing owner '" + ownerAttribute + "'",
                        List.of(), List.of(), Set.of("attribute:" + ownerAttribute)
                    );
                }
                distinctActiveOwners.add(owner);
                activeEventIds.add(t.sourceEventId());
            }
        }

        if (distinctActiveOwners.size() > 1) {
            return ScopeCompletenessEvaluator.result(
                this, context, scope, boundary,
                EvaluationStatus.VIOLATED,
                EvaluationReasonCode.PREDICATE_VIOLATED,
                "Multiple distinct active owners (" + distinctActiveOwners.size() + ") for key '" + uniquenessKey + "'",
                activeEventIds, activeEventIds, Set.of()
            );
        }

        return ScopeCompletenessEvaluator.result(
            this, context, scope, boundary,
            EvaluationStatus.SATISFIED,
            EvaluationReasonCode.PREDICATE_SATISFIED,
            "At most one distinct active owner observed for key '" + uniquenessKey + "'",
            allSupporting, List.of(), Set.of()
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
        private String uniquenessKeyAttribute;
        private String ownerAttribute;
        private Set<String> activeStates = Set.of();
        private EvaluationBoundary boundary = EvaluationBoundary.BUNDLE_WINDOW;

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

        public Builder uniquenessKeyAttribute(String uniquenessKeyAttribute) {
            this.uniquenessKeyAttribute = uniquenessKeyAttribute;
            return this;
        }

        public Builder ownerAttribute(String ownerAttribute) {
            this.ownerAttribute = ownerAttribute;
            return this;
        }

        public Builder activeStates(Set<String> activeStates) {
            this.activeStates = Set.copyOf(activeStates);
            return this;
        }

        public Builder boundary(EvaluationBoundary boundary) {
            this.boundary = boundary;
            return this;
        }

        public UniquenessInvariant build() {
            return new UniquenessInvariant(this);
        }
    }
}
