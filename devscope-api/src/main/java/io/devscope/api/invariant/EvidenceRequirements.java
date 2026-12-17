package io.devscope.api.invariant;

import io.devscope.api.evidence.EventType;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * Declarative evidence preconditions required by an invariant before it can produce a
 * {@link EvaluationStatus#SATISFIED} or {@link EvaluationStatus#VIOLATED} decision.
 */
public record EvidenceRequirements(
    Set<EventType> requiredEventTypes,
    Set<String> requiredAttributes,
    boolean requireTransactionOutcomeKnown,
    boolean requireCompleteCorrelation,
    boolean requireNoRelevantEvidenceLoss,
    boolean requireCausalOrder,
    boolean requireCompletePopulation
) {
    public EvidenceRequirements {
        Objects.requireNonNull(requiredEventTypes, "requiredEventTypes must not be null");
        Objects.requireNonNull(requiredAttributes, "requiredAttributes must not be null");
        requiredEventTypes = requiredEventTypes.isEmpty()
            ? Set.of()
            : Collections.unmodifiableSet(EnumSet.copyOf(requiredEventTypes));
        requiredAttributes = Collections.unmodifiableSet(new TreeSet<>(requiredAttributes));
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private final Set<EventType> requiredEventTypes = EnumSet.noneOf(EventType.class);
        private final Set<String> requiredAttributes = new TreeSet<>();
        private boolean requireTransactionOutcomeKnown;
        private boolean requireCompleteCorrelation;
        private boolean requireNoRelevantEvidenceLoss = true;
        private boolean requireCausalOrder;
        private boolean requireCompletePopulation;

        private Builder() {
        }

        public Builder requiredEventType(EventType eventType) {
            this.requiredEventTypes.add(Objects.requireNonNull(eventType));
            return this;
        }

        public Builder requiredAttribute(String attributeKey) {
            if (attributeKey == null || attributeKey.isBlank()) {
                throw new IllegalArgumentException("attributeKey must not be blank");
            }
            this.requiredAttributes.add(attributeKey);
            return this;
        }

        public Builder requireTransactionOutcomeKnown(boolean value) {
            this.requireTransactionOutcomeKnown = value;
            return this;
        }

        public Builder requireCompleteCorrelation(boolean value) {
            this.requireCompleteCorrelation = value;
            return this;
        }

        public Builder requireNoRelevantEvidenceLoss(boolean value) {
            this.requireNoRelevantEvidenceLoss = value;
            return this;
        }

        public Builder requireCausalOrder(boolean value) {
            this.requireCausalOrder = value;
            return this;
        }

        public Builder requireCompletePopulation(boolean value) {
            this.requireCompletePopulation = value;
            return this;
        }

        public EvidenceRequirements build() {
            return new EvidenceRequirements(
                requiredEventTypes,
                requiredAttributes,
                requireTransactionOutcomeKnown,
                requireCompleteCorrelation,
                requireNoRelevantEvidenceLoss,
                requireCausalOrder,
                requireCompletePopulation
            );
        }
    }
}
