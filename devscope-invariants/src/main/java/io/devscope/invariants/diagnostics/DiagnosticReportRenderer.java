package io.devscope.invariants.diagnostics;

import io.devscope.api.invariant.InvariantEvaluationResult;
import io.devscope.evidence.completeness.EvidenceCompleteness;
import io.devscope.evidence.model.AttributeValue;
import io.devscope.evidence.model.EvidenceBundle;
import io.devscope.evidence.model.EvidenceEvent;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/**
 * Deterministic, read-only plain-text presentation of a diagnostic projection.
 * The renderer resolves event references from the supplied bundle but never evaluates,
 * mutates, persists, or infers evidence.
 */
public final class DiagnosticReportRenderer {

    private static final int DEFAULT_MAX_SUPPORTING_EVENTS = 20;
    private static final Set<String> SAFE_ATTRIBUTE_KEYS = Set.of(
        "previousState", "newState", "state.from", "state.to", "exception.type", "async.phase"
    );

    private final int maxSupportingEvents;

    public DiagnosticReportRenderer() {
        this(DEFAULT_MAX_SUPPORTING_EVENTS);
    }

    public DiagnosticReportRenderer(int maxSupportingEvents) {
        if (maxSupportingEvents <= 0) {
            throw new IllegalArgumentException("maxSupportingEvents must be > 0");
        }
        this.maxSupportingEvents = maxSupportingEvents;
    }

    public String render(
        DiagnosticProjector.Projection projection,
        EvidenceBundle bundle
    ) {
        Objects.requireNonNull(projection, "projection must not be null");
        Objects.requireNonNull(bundle, "bundle must not be null");

        Map<String, EvidenceEvent> eventsById = new TreeMap<>();
        for (EvidenceEvent event : bundle.events()) {
            if (event != null && event.eventId() != null) {
                eventsById.putIfAbsent(event.eventId(), event);
            }
        }

        StringBuilder out = new StringBuilder(2048);
        line(out, "DevScope Investigation Report");
        line(out, "Finding status: " + projection.status().name());
        line(out, "");

        line(out, "Invariant verdicts:");
        if (projection.invariantResults().isEmpty()) {
            line(out, "- none");
        } else {
            for (InvariantEvaluationResult result : projection.invariantResults()) {
                line(out, "- " + result.invariantId() + " v" + result.invariantVersion()
                    + " | verdict=" + result.status().name()
                    + " | reason=" + result.reasonCode().name());
                line(out, "  explanation: " + result.explanation());
            }
        }
        line(out, "");

        line(out, "Localization:");
        DiagnosticProjector.Localization localization = projection.localization();
        line(out, "- level: " + localization.level().name());
        line(out, "- event: " + optional(localization.eventId()));
        line(out, "- operation: " + optional(localization.operationName()));
        line(out, "- entity: " + entity(localization));
        line(out, "- trace: " + optional(localization.traceId()));
        line(out, "- transaction: " + optional(localization.transactionId()));
        line(out, "");

        line(out, "Observed facts:");
        if (projection.observedFacts().isEmpty()) {
            line(out, "- none");
        } else {
            for (DiagnosticProjector.Fact fact : projection.observedFacts()) {
                line(out, "- [" + fact.kind() + "] " + fact.description()
                    + references(fact.eventIds()));
            }
        }
        line(out, "");

        renderEvidenceSection(out, "Supporting evidence", projection.supportingEventIds(), eventsById);
        renderEvidenceSection(out, "Contradicting evidence", projection.contradictingEventIds(), eventsById);

        line(out, "Supported mechanisms:");
        if (projection.supportedMechanisms().isEmpty()) {
            line(out, "- none established by explicit evidence");
        } else {
            projection.supportedMechanisms().stream()
                .sorted(Comparator.comparing(DiagnosticProjector.Mechanism::mechanismId))
                .forEach(mechanism -> line(out, "- " + mechanism.mechanismId() + ": "
                    + mechanism.statement() + references(mechanism.supportingEventIds())));
        }
        line(out, "");

        line(out, "Evidence completeness:");
        renderCompleteness(out, bundle.completeness());
        line(out, "- missing evidence: " + listOrNone(projection.missingEvidence()));
        line(out, "");

        line(out, "Limitations and unknowns:");
        line(out, "- Root cause is undetermined unless an explicitly supported mechanism is listed above.");
        if (projection.status() == DiagnosticProjector.Status.INCONCLUSIVE) {
            line(out, "- The available evidence is insufficient for a stronger conclusion.");
        }
        if (projection.status() == DiagnosticProjector.Status.CONTRADICTORY) {
            line(out, "- Contradictory evidence is retained; no competing explanation was selected as established.");
        }
        line(out, "");

        line(out, "Suggested next inspection:");
        if (localization.eventId().isPresent()) {
            line(out, "- Inspect localized event " + localization.eventId().get()
                + " and the supporting evidence references above.");
        } else if (!projection.supportingEventIds().isEmpty()) {
            line(out, "- Inspect the supporting evidence references above; no single event was localized.");
        } else {
            line(out, "- Inspect the invariant requirements and missing evidence before drawing a conclusion.");
        }

        return out.toString();
    }

    private void renderEvidenceSection(
        StringBuilder out,
        String title,
        List<String> eventIds,
        Map<String, EvidenceEvent> eventsById
    ) {
        line(out, title + ":");
        List<String> sortedIds = eventIds == null ? List.of() : eventIds.stream().sorted().toList();
        if (sortedIds.isEmpty()) {
            line(out, "- none");
            line(out, "");
            return;
        }
        int rendered = Math.min(maxSupportingEvents, sortedIds.size());
        for (int i = 0; i < rendered; i++) {
            String eventId = sortedIds.get(i);
            EvidenceEvent event = eventsById.get(eventId);
            line(out, "- " + eventDescription(eventId, event));
        }
        if (sortedIds.size() > rendered) {
            line(out, "- ... " + (sortedIds.size() - rendered) + " additional event reference(s) omitted");
        }
        line(out, "");
    }

    private static String eventDescription(String eventId, EvidenceEvent event) {
        if (event == null) {
            return eventId + " | not present in supplied evidence bundle";
        }
        List<String> details = new ArrayList<>();
        details.add("type=" + event.eventType().name());
        details.add("operation=" + event.operation().name());
        details.add("outcome=" + event.operation().outcome().name());
        event.execution().entityType().ifPresent(type -> details.add("entityType=" + type));
        event.execution().entityId().ifPresent(id -> details.add("entityId=" + id));
        safeAttributes(event.attributes()).forEach((key, value) -> details.add(key + "=" + value));
        return eventId + " | " + String.join(", ", details);
    }

    private static Map<String, String> safeAttributes(Map<String, AttributeValue> attributes) {
        Map<String, String> safe = new TreeMap<>();
        if (attributes == null) {
            return safe;
        }
        attributes.forEach((key, value) -> {
            if (SAFE_ATTRIBUTE_KEYS.contains(key) && value != null) {
                safe.put(key, attributeValue(value));
            }
        });
        return safe;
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

    private static void renderCompleteness(StringBuilder out, EvidenceCompleteness completeness) {
        if (completeness == null) {
            line(out, "- status: unknown (no completeness metadata supplied)");
            return;
        }
        line(out, "- fully complete: " + completeness.isFullyComplete());
        line(out, "- dropped events: " + completeness.droppedEventCount());
        line(out, "- queue overflows: " + completeness.queueOverflowCount());
        line(out, "- sampling applied: " + completeness.samplingApplied());
        line(out, "- missing sources: " + listOrNone(completeness.missingSources()));
    }

    private static String entity(DiagnosticProjector.Localization localization) {
        String type = optional(localization.entityType());
        String id = optional(localization.entityId());
        if ("none".equals(type) && "none".equals(id)) {
            return "none";
        }
        return type + "/" + id;
    }

    private static String references(List<String> ids) {
        return ids == null || ids.isEmpty() ? "" : " | references=" + String.join(",", ids.stream().sorted().toList());
    }

    private static String optional(Optional<String> value) {
        return value == null || value.isEmpty() ? "none" : value.get();
    }

    private static String listOrNone(Iterable<String> values) {
        if (values == null) {
            return "none";
        }
        List<String> sorted = new ArrayList<>();
        values.forEach(sorted::add);
        sorted.sort(String::compareTo);
        return sorted.isEmpty() ? "none" : String.join(", ", sorted);
    }

    private static void line(StringBuilder out, String value) {
        out.append(value).append('\n');
    }
}
