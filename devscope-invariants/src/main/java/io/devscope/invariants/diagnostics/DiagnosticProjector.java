package io.devscope.invariants.diagnostics;

import io.devscope.api.evidence.EventType;
import io.devscope.api.evidence.Outcome;
import io.devscope.api.evidence.RelationshipType;
import io.devscope.api.invariant.EvaluationStatus;
import io.devscope.api.invariant.InvariantEvaluationResult;
import io.devscope.evidence.completeness.EvidenceCompleteness;
import io.devscope.evidence.model.AttributeValue;
import io.devscope.evidence.model.EvidenceBundle;
import io.devscope.evidence.model.EvidenceEvent;
import io.devscope.evidence.model.EvidenceRelationship;
import io.devscope.invariants.ordering.CausalOrderAnalyzer;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * Deterministic, read-only projection from persisted evidence and invariant results.
 * This class reports only evidence-backed observations; it never promotes an association
 * or an incomplete handoff into a root-cause claim.
 */
public final class DiagnosticProjector {

    private static final Comparator<InvariantEvaluationResult> RESULT_ORDER =
        Comparator.comparing(InvariantEvaluationResult::invariantId)
            .thenComparing(InvariantEvaluationResult::invariantVersion)
            .thenComparing(InvariantEvaluationResult::evaluationId);

    public Projection project(EvidenceBundle bundle, List<InvariantEvaluationResult> invariantResults) {
        Objects.requireNonNull(bundle, "bundle must not be null");
        Objects.requireNonNull(invariantResults, "invariantResults must not be null");

        List<InvariantEvaluationResult> results = invariantResults.stream()
            .filter(Objects::nonNull)
            .sorted(RESULT_ORDER)
            .toList();
        List<EvidenceEvent> events = bundle.events().stream()
            .filter(Objects::nonNull)
            .sorted(Comparator.comparing(EvidenceEvent::eventId))
            .toList();
        CausalOrderAnalyzer ordering = new CausalOrderAnalyzer(events);

        Set<String> supporting = new TreeSet<>();
        Set<String> contradicting = new TreeSet<>();
        Set<String> missing = new TreeSet<>();
        List<Fact> facts = new ArrayList<>();
        List<Mechanism> mechanisms = new ArrayList<>();

        for (InvariantEvaluationResult result : results) {
            supporting.addAll(result.supportingEventIds());
            contradicting.addAll(result.contradictingEventIds());
            missing.addAll(result.missingEvidence());
            facts.add(new Fact(
                "invariant." + result.status().name().toLowerCase(),
                result.explanation(),
                mergeIds(result.supportingEventIds(), result.contradictingEventIds())
            ));
        }

        EvidenceCompleteness completeness = bundle.completeness();
        if (completeness.droppedEventCount() > 0 || completeness.queueOverflowCount() > 0) {
            missing.add("evidence.loss");
            facts.add(new Fact(
                "evidence.loss",
                "Bundle reports dropped or overflowed evidence",
                List.of()
            ));
        }
        if (!completeness.missingSources().isEmpty()) {
            missing.addAll(completeness.missingSources());
        }
        if (completeness.samplingApplied()) {
            missing.add("evidence.sampling");
        }

        for (EvidenceEvent event : events) {
            if (event.eventType() == EventType.SERVICE_OPERATION
                && "async".equals(prefix(event.operation().name()))) {
                facts.add(new Fact(
                    "async." + attribute(event, "async.phase").orElse("unknown").toLowerCase(),
                    "Observed async lifecycle event " + event.eventId(),
                    List.of(event.eventId())
                ));
            }
        }

        for (EvidenceEvent event : events) {
            if (!isAsyncCompletion(event) || event.operation().outcome() != Outcome.FAILURE) {
                continue;
            }
            Optional<String> submitId = causalTarget(event, RelationshipType.ASYNC_FOLLOWS_FROM);
            if (submitId.isPresent() && containsEvent(events, submitId.get())) {
                mechanisms.add(new Mechanism(
                    "ASYNC_TASK_FAILURE_OBSERVED",
                    "An async completion with FAILURE explicitly follows a captured submission",
                    List.of(event.eventId(), submitId.get())
                ));
            }
        }

        for (EvidenceEvent event : events) {
            if (event.eventType() == EventType.TRANSACTION_ROLLBACK
                && event.execution().transactionId().isPresent()) {
                mechanisms.add(new Mechanism(
                    "TRANSACTION_ROLLBACK_OBSERVED",
                    "A transaction rollback event was explicitly observed",
                    List.of(event.eventId())
                ));
            }
        }

        if (ordering.hasContradiction()) {
            contradicting.addAll(events.stream().map(EvidenceEvent::eventId).toList());
            facts.add(new Fact(
                "causal.contradiction",
                "Causal or same-instance ordering contains a contradiction",
                new ArrayList<>(contradicting)
            ));
        }

        Localization localization = localize(events, results, supporting);
        Status status = resolveStatus(results, localization, mechanisms, ordering, missing);

        return new Projection(
            status,
            List.copyOf(facts),
            results,
            localization,
            mechanisms.stream().sorted(Comparator.comparing(Mechanism::mechanismId)).toList(),
            List.copyOf(contradicting),
            List.copyOf(missing),
            List.copyOf(supporting)
        );
    }

    private static Status resolveStatus(
        List<InvariantEvaluationResult> results,
        Localization localization,
        List<Mechanism> mechanisms,
        CausalOrderAnalyzer ordering,
        Set<String> missing
    ) {
        if (ordering.hasContradiction()
            || results.stream().anyMatch(r -> r.status() == EvaluationStatus.CONTRADICTORY)) {
            return Status.CONTRADICTORY;
        }
        if (!mechanisms.isEmpty() && !missing.isEmpty()) {
            // Mechanism observations may coexist with unrelated loss, but the projection must
            // not claim a complete explanation while required evidence is missing.
            return Status.INCONCLUSIVE;
        }
        if (!mechanisms.isEmpty()) {
            return Status.MECHANISM_SUPPORTED;
        }
        if (results.stream().anyMatch(r -> r.status() == EvaluationStatus.INCONCLUSIVE)
            || !missing.isEmpty()) {
            return Status.INCONCLUSIVE;
        }
        if (results.stream().anyMatch(r -> r.status() == EvaluationStatus.VIOLATED)) {
            return localization.level() == LocalizationLevel.NONE ? Status.VIOLATED : Status.LOCALIZED;
        }
        return Status.OBSERVED_ONLY;
    }

    private static Localization localize(
        List<EvidenceEvent> events,
        List<InvariantEvaluationResult> results,
        Set<String> supporting
    ) {
        Optional<InvariantEvaluationResult> violation = results.stream()
            .filter(r -> r.status() == EvaluationStatus.VIOLATED)
            .findFirst();
        if (violation.isEmpty()) {
            return Localization.none();
        }
        String eventId = violation.get().supportingEventIds().stream().sorted().findFirst().orElse(null);
        String selectedEventId = eventId;
        EvidenceEvent event = selectedEventId == null ? null : events.stream()
            .filter(candidate -> candidate.eventId().equals(selectedEventId))
            .findFirst()
            .orElse(null);
        if (event == null && !supporting.isEmpty()) {
            eventId = supporting.stream().findFirst().orElse(null);
            String selected = eventId;
            event = events.stream().filter(candidate -> candidate.eventId().equals(selected)).findFirst().orElse(null);
        }
        if (event == null) {
            return Localization.none();
        }
        LocalizationLevel level = event.execution().transactionId().isPresent()
            ? LocalizationLevel.TRANSACTION
            : LocalizationLevel.OPERATION;
        return new Localization(
            level,
            Optional.of(event.eventId()),
            Optional.ofNullable(event.operation().name()),
            event.execution().traceId(),
            event.execution().transactionId(),
            event.execution().entityType(),
            event.execution().entityId()
        );
    }

    private static boolean isAsyncCompletion(EvidenceEvent event) {
        return event.eventType() == EventType.SERVICE_OPERATION
            && "async.complete".equals(event.operation().name())
            && "COMPLETE".equals(attribute(event, "async.phase").orElse(null));
    }

    private static Optional<String> causalTarget(EvidenceEvent event, RelationshipType type) {
        return event.relationships().stream()
            .filter(rel -> rel.type() == type)
            .map(EvidenceRelationship::targetEventId)
            .sorted()
            .findFirst();
    }

    private static boolean containsEvent(List<EvidenceEvent> events, String eventId) {
        return events.stream().anyMatch(event -> event.eventId().equals(eventId));
    }

    private static Optional<String> attribute(EvidenceEvent event, String key) {
        AttributeValue value = event.attributes().get(key);
        if (value == null) {
            return Optional.empty();
        }
        return Optional.of(attributeValue(value));
    }

    private static String attributeValue(AttributeValue value) {
        return switch (value) {
            case AttributeValue.BooleanValue v -> Boolean.toString(v.value());
            case AttributeValue.IntegerValue v -> Long.toString(v.value());
            case AttributeValue.DecimalValue v -> v.value().toPlainString();
            case AttributeValue.StringValue v -> v.value();
            case AttributeValue.EnumValue v -> v.value();
            case AttributeValue.TokenizedIdValue v -> v.value();
        };
    }

    private static String prefix(String operationName) {
        int dot = operationName == null ? -1 : operationName.indexOf('.');
        return dot < 0 ? operationName : operationName.substring(0, dot);
    }

    private static List<String> mergeIds(List<String> first, List<String> second) {
        Set<String> ids = new TreeSet<>();
        ids.addAll(first);
        ids.addAll(second);
        return List.copyOf(ids);
    }

    public enum Status {
        OBSERVED_ONLY,
        VIOLATED,
        LOCALIZED,
        MECHANISM_SUPPORTED,
        INCONCLUSIVE,
        CONTRADICTORY
    }

    public enum LocalizationLevel {
        NONE,
        EVENT,
        OPERATION,
        TRANSACTION
    }

    public record Fact(String kind, String description, List<String> eventIds) {
        public Fact {
            eventIds = eventIds == null ? List.of() : eventIds.stream().sorted().toList();
        }
    }

    public record Mechanism(String mechanismId, String statement, List<String> supportingEventIds) {
        public Mechanism {
            supportingEventIds = supportingEventIds == null ? List.of() : supportingEventIds.stream().sorted().toList();
        }
    }

    public record Localization(
        LocalizationLevel level,
        Optional<String> eventId,
        Optional<String> operationName,
        Optional<String> traceId,
        Optional<String> transactionId,
        Optional<String> entityType,
        Optional<String> entityId
    ) {
        public Localization {
            Objects.requireNonNull(level, "level must not be null");
            eventId = eventId == null ? Optional.empty() : eventId;
            operationName = operationName == null ? Optional.empty() : operationName;
            traceId = traceId == null ? Optional.empty() : traceId;
            transactionId = transactionId == null ? Optional.empty() : transactionId;
            entityType = entityType == null ? Optional.empty() : entityType;
            entityId = entityId == null ? Optional.empty() : entityId;
        }

        public static Localization none() {
            return new Localization(
                LocalizationLevel.NONE,
                Optional.empty(), Optional.empty(), Optional.empty(),
                Optional.empty(), Optional.empty(), Optional.empty()
            );
        }
    }

    public record Projection(
        Status status,
        List<Fact> observedFacts,
        List<InvariantEvaluationResult> invariantResults,
        Localization localization,
        List<Mechanism> supportedMechanisms,
        List<String> contradictingEventIds,
        List<String> missingEvidence,
        List<String> supportingEventIds
    ) {
        public Projection {
            Objects.requireNonNull(status, "status must not be null");
            observedFacts = observedFacts == null ? List.of() : List.copyOf(observedFacts);
            invariantResults = invariantResults == null ? List.of() : List.copyOf(invariantResults);
            Objects.requireNonNull(localization, "localization must not be null");
            supportedMechanisms = supportedMechanisms == null ? List.of() : List.copyOf(supportedMechanisms);
            contradictingEventIds = contradictingEventIds == null ? List.of() : contradictingEventIds.stream().sorted().toList();
            missingEvidence = missingEvidence == null ? List.of() : missingEvidence.stream().sorted().toList();
            supportingEventIds = supportingEventIds == null ? List.of() : supportingEventIds.stream().sorted().toList();
        }
    }
}
