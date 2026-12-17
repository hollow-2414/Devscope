package io.devscope.invariants.families;

import io.devscope.api.evidence.EventType;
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
import io.devscope.invariants.completeness.ScopeCompletenessEvaluator;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Verifies that a stored counter attribute on a parent entity matches an aggregate (SUM or COUNT)
 * over explicitly scoped child records. Requires explicit population completeness beyond bundle-level
 * {@code stateSnapshotComplete} and preserves repeated child records.
 */
public final class CounterReconciliationInvariant implements Invariant {

    public enum Aggregation {
        SUM,
        COUNT
    }

    private final String id;
    private final String version;
    private final String description;
    private final InvariantMetadata metadata;
    private final EvidenceRequirements requirements;
    private final String parentEntityType;
    private final String storedCounterAttribute;
    private final String populationKeyAttribute;
    private final String expectedChildCountAttribute;
    private final String childEntityType;
    private final String childAmountAttribute;
    private final Aggregation aggregation;
    private final EvaluationBoundary boundary;

    private CounterReconciliationInvariant(Builder builder) {
        this.id = FamilySupport.requireNonBlank(builder.id, "id");
        this.version = FamilySupport.requireNonBlank(builder.version, "version");
        this.description = FamilySupport.requireNonBlank(builder.description, "description");
        this.metadata = Objects.requireNonNull(builder.metadata, "metadata must not be null");
        this.parentEntityType = FamilySupport.requireNonBlank(builder.parentEntityType, "parentEntityType");
        this.storedCounterAttribute = FamilySupport.requireNonBlank(builder.storedCounterAttribute, "storedCounterAttribute");
        this.populationKeyAttribute = FamilySupport.requireNonBlank(builder.populationKeyAttribute, "populationKeyAttribute");
        this.expectedChildCountAttribute = FamilySupport.requireNonBlank(builder.expectedChildCountAttribute, "expectedChildCountAttribute");
        this.childEntityType = FamilySupport.requireNonBlank(builder.childEntityType, "childEntityType");
        this.aggregation = Objects.requireNonNull(builder.aggregation, "aggregation must not be null");
        this.childAmountAttribute = aggregation == Aggregation.SUM
            ? FamilySupport.requireNonBlank(builder.childAmountAttribute, "childAmountAttribute")
            : builder.childAmountAttribute;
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

        List<EvidenceSummaryView> parents = context.events().stream()
            .filter(e -> e.entityType().map(parentEntityType::equals).orElse(false))
            .filter(e -> e.decimalAttribute(storedCounterAttribute).isPresent())
            .toList();

        if (parents.isEmpty()) {
            return List.of(ScopeCompletenessEvaluator.result(
                this, context, ScopeIdentity.bundleScope(boundary), boundary,
                EvaluationStatus.NOT_EVALUATED,
                EvaluationReasonCode.SCOPE_NOT_APPLICABLE,
                "No parent counter snapshot observed for entityType '" + parentEntityType + "'",
                List.of(), List.of(), Set.of()
            ));
        }

        List<InvariantEvaluationResult> results = new ArrayList<>(parents.size());
        for (EvidenceSummaryView parent : parents) {
            ScopeIdentity scope = new ScopeIdentity(
                parent.entityType(), parent.entityId(), parent.traceId(), parent.transactionId(), boundary
            );

            Optional<InvariantEvaluationResult> txCheck = FamilySupport.checkTransactionBoundary(
                this, context, boundary, scope, parent.transactionId(),
                parent.transactionId().map(context::transactionOutcome).orElse(io.devscope.api.evidence.Outcome.UNKNOWN),
                parent.eventId()
            );
            if (txCheck.isPresent()) {
                results.add(txCheck.get());
                continue;
            }

            Optional<String> popKeyOpt = parent.scalarAttribute(populationKeyAttribute);
            Optional<Long> expectedCountOpt = parent.integerAttribute(expectedChildCountAttribute);
            if (popKeyOpt.isEmpty() || expectedCountOpt.isEmpty()) {
                results.add(ScopeCompletenessEvaluator.result(
                    this, context, scope, boundary,
                    EvaluationStatus.INCONCLUSIVE,
                    EvaluationReasonCode.POPULATION_INCOMPLETE,
                    "Parent snapshot lacks explicit population key or expected child count",
                    List.of(parent.eventId()), List.of(), Set.of("population.boundary")
                ));
                continue;
            }

            String popKey = popKeyOpt.get();
            long expectedCount = expectedCountOpt.get();
            List<EvidenceSummaryView> children = context.events().stream()
                .filter(e -> !e.eventId().equals(parent.eventId()))
                .filter(e -> e.entityType().map(childEntityType::equals).orElse(false))
                .filter(e -> e.scalarAttribute(populationKeyAttribute).map(popKey::equals).orElse(false))
                .toList();

            if (children.size() != expectedCount) {
                results.add(ScopeCompletenessEvaluator.result(
                    this, context, scope, boundary,
                    EvaluationStatus.INCONCLUSIVE,
                    EvaluationReasonCode.POPULATION_INCOMPLETE,
                    "Observed " + children.size() + " child records for key '" + popKey + "', expected " + expectedCount,
                    List.of(parent.eventId()), List.of(), Set.of("population.members")
                ));
                continue;
            }

            results.add(reconcileChildren(context, scope, parent, children));
        }
        return List.copyOf(results);
    }

    private InvariantEvaluationResult reconcileChildren(
        InvariantEvaluationContext context,
        ScopeIdentity scope,
        EvidenceSummaryView parent,
        List<EvidenceSummaryView> children
    ) {
        BigDecimal stored = parent.decimalAttribute(storedCounterAttribute).orElseThrow();
        BigDecimal aggregate = BigDecimal.ZERO;
        List<String> supporting = new ArrayList<>();
        supporting.add(parent.eventId());

        Map<String, BigDecimal> seenChildValues = new HashMap<>();
        for (EvidenceSummaryView child : children) {
            if (!child.missingFields().isEmpty()) {
                return ScopeCompletenessEvaluator.result(
                    this, context, scope, boundary,
                    EvaluationStatus.INCONCLUSIVE,
                    EvaluationReasonCode.MISSING_REQUIRED_EVIDENCE,
                    "Child record '" + child.eventId() + "' has missing/redacted fields",
                    List.of(), List.of(), child.missingFields()
                );
            }
            supporting.add(child.eventId());
            if (aggregation == Aggregation.COUNT) {
                aggregate = aggregate.add(BigDecimal.ONE);
            } else {
                Optional<BigDecimal> amtOpt = child.decimalAttribute(childAmountAttribute);
                if (amtOpt.isEmpty()) {
                    return ScopeCompletenessEvaluator.result(
                        this, context, scope, boundary,
                        EvaluationStatus.INCONCLUSIVE,
                        EvaluationReasonCode.MISSING_REQUIRED_EVIDENCE,
                        "Child record '" + child.eventId() + "' is missing attribute '" + childAmountAttribute + "'",
                        List.of(), List.of(), Set.of("attribute:" + childAmountAttribute)
                    );
                }
                BigDecimal amt = amtOpt.get();
                if (child.entityId().isPresent()) {
                    String childId = child.entityId().get();
                    BigDecimal prior = seenChildValues.putIfAbsent(childId, amt);
                    if (prior != null && prior.compareTo(amt) != 0) {
                        return ScopeCompletenessEvaluator.result(
                            this, context, scope, boundary,
                            EvaluationStatus.CONTRADICTORY,
                            EvaluationReasonCode.CONTRADICTORY_STATE_HISTORY,
                            "Conflicting values for duplicate child entityId '" + childId + "'",
                            List.of(), List.of(child.eventId()), Set.of()
                        );
                    }
                }
                aggregate = aggregate.add(amt);
            }
        }

        if (stored.compareTo(aggregate) == 0) {
            return ScopeCompletenessEvaluator.result(
                this, context, scope, boundary,
                EvaluationStatus.SATISFIED,
                EvaluationReasonCode.PREDICATE_SATISFIED,
                "Stored counter " + stored.toPlainString() + " matches aggregated value " + aggregate.toPlainString(),
                supporting, List.of(), Set.of()
            );
        }
        return ScopeCompletenessEvaluator.result(
            this, context, scope, boundary,
            EvaluationStatus.VIOLATED,
            EvaluationReasonCode.PREDICATE_VIOLATED,
            "Stored counter " + stored.toPlainString() + " does not match aggregated value " + aggregate.toPlainString(),
            supporting, List.of(), Set.of()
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
        private String parentEntityType;
        private String storedCounterAttribute;
        private String populationKeyAttribute;
        private String expectedChildCountAttribute;
        private String childEntityType;
        private String childAmountAttribute;
        private Aggregation aggregation = Aggregation.SUM;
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

        public Builder parentEntityType(String parentEntityType) {
            this.parentEntityType = parentEntityType;
            return this;
        }

        public Builder storedCounterAttribute(String storedCounterAttribute) {
            this.storedCounterAttribute = storedCounterAttribute;
            return this;
        }

        public Builder populationKeyAttribute(String populationKeyAttribute) {
            this.populationKeyAttribute = populationKeyAttribute;
            return this;
        }

        public Builder expectedChildCountAttribute(String expectedChildCountAttribute) {
            this.expectedChildCountAttribute = expectedChildCountAttribute;
            return this;
        }

        public Builder childEntityType(String childEntityType) {
            this.childEntityType = childEntityType;
            return this;
        }

        public Builder childAmountAttribute(String childAmountAttribute) {
            this.childAmountAttribute = childAmountAttribute;
            return this;
        }

        public Builder aggregation(Aggregation aggregation) {
            this.aggregation = aggregation;
            return this;
        }

        public Builder boundary(EvaluationBoundary boundary) {
            this.boundary = boundary;
            return this;
        }

        public CounterReconciliationInvariant build() {
            return new CounterReconciliationInvariant(this);
        }
    }
}
