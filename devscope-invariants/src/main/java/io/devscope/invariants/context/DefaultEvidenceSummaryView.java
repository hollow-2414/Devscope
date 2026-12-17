package io.devscope.invariants.context;

import io.devscope.api.evidence.CompletenessStatus;
import io.devscope.api.evidence.EventType;
import io.devscope.api.evidence.EvidenceOrigin;
import io.devscope.api.evidence.OperationKind;
import io.devscope.api.evidence.Outcome;
import io.devscope.api.invariant.EvidenceSummaryView;
import io.devscope.evidence.model.AttributeValue;
import io.devscope.evidence.model.EvidenceEvent;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Read-only adapter exposing an {@link EvidenceEvent} through {@link EvidenceSummaryView}.
 */
public final class DefaultEvidenceSummaryView implements EvidenceSummaryView {

    private final EvidenceEvent event;

    public DefaultEvidenceSummaryView(EvidenceEvent event) {
        this.event = Objects.requireNonNull(event, "event must not be null");
    }

    @Override
    public String eventId() {
        return event.eventId();
    }

    @Override
    public EventType eventType() {
        return event.eventType();
    }

    @Override
    public String operationName() {
        return event.operation().name();
    }

    @Override
    public OperationKind operationKind() {
        return event.operation().kind();
    }

    @Override
    public Outcome outcome() {
        return event.operation().outcome();
    }

    @Override
    public String serviceName() {
        return event.service().name();
    }

    @Override
    public Optional<String> serviceInstanceId() {
        return event.service().instanceId();
    }

    @Override
    public Instant observedAt() {
        return event.timing().observedAt();
    }

    @Override
    public Optional<Instant> sourceTimestamp() {
        return event.timing().sourceTimestamp();
    }

    @Override
    public Optional<Long> monotonicTimeNanos() {
        return event.timing().monotonicTimeNanos();
    }

    @Override
    public Optional<Long> sequenceNumber() {
        return event.timing().sequenceNumber();
    }

    @Override
    public Optional<String> traceId() {
        return event.execution().traceId();
    }

    @Override
    public Optional<String> spanId() {
        return event.execution().spanId();
    }

    @Override
    public Optional<String> parentSpanId() {
        return event.execution().parentSpanId();
    }

    @Override
    public Optional<String> transactionId() {
        return event.execution().transactionId();
    }

    @Override
    public Optional<String> messageId() {
        return event.execution().messageId();
    }

    @Override
    public Optional<String> correlationId() {
        return event.execution().correlationId();
    }

    @Override
    public Optional<String> entityType() {
        return event.execution().entityType();
    }

    @Override
    public Optional<String> entityId() {
        return event.execution().entityId();
    }

    @Override
    public EvidenceOrigin origin() {
        return event.provenance().origin();
    }

    @Override
    public CompletenessStatus completenessStatus() {
        return event.eventCompleteness();
    }

    @Override
    public Set<String> missingFields() {
        return event.missingFields();
    }

    @Override
    public Optional<String> scalarAttribute(String key) {
        AttributeValue val = event.attributes().get(key);
        if (val == null) {
            return Optional.empty();
        }
        return Optional.of(switch (val) {
            case AttributeValue.BooleanValue v -> Boolean.toString(v.value());
            case AttributeValue.IntegerValue v -> Long.toString(v.value());
            case AttributeValue.DecimalValue v -> v.value().toPlainString();
            case AttributeValue.StringValue v -> v.value();
            case AttributeValue.EnumValue v -> v.value();
            case AttributeValue.TokenizedIdValue v -> v.value();
        });
    }

    @Override
    public Optional<Long> integerAttribute(String key) {
        AttributeValue val = event.attributes().get(key);
        if (val instanceof AttributeValue.IntegerValue intVal) {
            return Optional.of(intVal.value());
        }
        return Optional.empty();
    }

    @Override
    public Optional<BigDecimal> decimalAttribute(String key) {
        AttributeValue val = event.attributes().get(key);
        if (val instanceof AttributeValue.DecimalValue decVal) {
            return Optional.of(decVal.value());
        }
        if (val instanceof AttributeValue.IntegerValue intVal) {
            return Optional.of(BigDecimal.valueOf(intVal.value()));
        }
        return Optional.empty();
    }

    @Override
    public Optional<Boolean> booleanAttribute(String key) {
        AttributeValue val = event.attributes().get(key);
        if (val instanceof AttributeValue.BooleanValue boolVal) {
            return Optional.of(boolVal.value());
        }
        return Optional.empty();
    }
}
