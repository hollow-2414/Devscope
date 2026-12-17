package io.devscope.spring.boot.autoconfigure.capture;

import io.devscope.api.capture.BundleAdmissionReceipt;
import io.devscope.api.evidence.CompletenessStatus;
import io.devscope.api.evidence.EventType;
import io.devscope.core.id.IdGenerator;
import io.devscope.core.privacy.IdentifierTokenizer;
import io.devscope.core.privacy.RedactionPolicy;
import io.devscope.core.time.EvidenceClock;
import io.devscope.evidence.model.AttributeValue;
import io.devscope.evidence.model.EvidenceAttributeSanitizer;
import io.devscope.evidence.model.EvidenceEvent;
import io.devscope.evidence.model.EvidenceProvenance;
import io.devscope.evidence.model.EvidenceRelationship;
import io.devscope.evidence.model.ExecutionContext;
import io.devscope.evidence.model.OperationInfo;
import io.devscope.evidence.model.ServiceIdentity;
import io.devscope.evidence.model.TimestampInfo;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** Process-local, synchronous normalization of direct observations before bounded collector admission.
 * Sources supply controlled metadata and explicit context. Correlation never implies event identity.
 * A source that knows observation identity is ambiguous can mark "source.eventEquivalence" missing.
 * The sink validates canonical events before persistence. Queue acceptance alone is provisional.
 */
final class CanonicalEvidenceAdmission {
    interface Sink {
        boolean submit(EvidenceEvent event);
        CompletionStage<BundleAdmissionReceipt> submitWithReceipt(EvidenceEvent event);
        void recordConstructionFailure();
    }

    record Observation(EventType type, OperationInfo operation, ExecutionContext context,
                       Map<String, AttributeValue> attributes, List<EvidenceRelationship> relationships,
                       Set<String> missingFields) {}

    private final Sink sink;
    private final RedactionPolicy policy;
    private final IdentifierTokenizer tokenizer;
    private final BooleanSupplier tokenizeEntity;
    private final BooleanSupplier strict;
    private final EvidenceClock clock;
    private final IdGenerator ids;
    private final Supplier<ServiceIdentity> service;
    private final AtomicLong sequence = new AtomicLong(1);

    CanonicalEvidenceAdmission(Sink sink, RedactionPolicy policy, IdentifierTokenizer tokenizer,
                               BooleanSupplier tokenizeEntity, BooleanSupplier strict, EvidenceClock clock,
                               IdGenerator ids, Supplier<ServiceIdentity> service) {
        this.sink = Objects.requireNonNull(sink);
        this.policy = Objects.requireNonNull(policy);
        this.tokenizer = tokenizer;
        this.tokenizeEntity = Objects.requireNonNull(tokenizeEntity);
        this.strict = Objects.requireNonNull(strict);
        this.clock = Objects.requireNonNull(clock);
        this.ids = Objects.requireNonNull(ids);
        this.service = Objects.requireNonNull(service);
    }

    Optional<String> submit(EvidenceProvenance source, Observation observation) {
        try {
            EvidenceEvent event = normalize(source, observation);
            return sink.submit(event) ? Optional.of(event.eventId()) : Optional.empty();
        } catch (RuntimeException failure) {
            failed(failure);
            return Optional.empty();
        }
    }

    CompletionStage<BundleAdmissionReceipt> submitWithReceipt(EvidenceProvenance source, Observation observation) {
        try {
            return sink.submitWithReceipt(normalize(source, observation));
        } catch (RuntimeException failure) {
            failed(failure);
            return CompletableFuture.completedFuture(BundleAdmissionReceipt.failed());
        }
    }

    private void failed(RuntimeException failure) {
        sink.recordConstructionFailure();
        if (strict.getAsBoolean()) {
            throw failure;
        }
    }

    EvidenceEvent normalize(EvidenceProvenance source, Observation observation) {
        var sanitized = EvidenceAttributeSanitizer.sanitize(observation.attributes(), policy);
        Set<String> missing = new TreeSet<>(observation.missingFields());
        missing.addAll(sanitized.removedFieldMarkers());
        ExecutionContext raw = observation.context();
        Optional<String> entity = raw.entityId().filter(id -> !id.isBlank());
        if (entity.isPresent() && tokenizeEntity.getAsBoolean()) {
            entity = tokenize(entity.get(), "execution.entityId", missing);
        }
        Optional<String> message = raw.messageId().flatMap(id -> tokenize(id, "execution.messageId", missing));
        ExecutionContext safe = new ExecutionContext(raw.traceId(), raw.spanId(), raw.parentSpanId(),
            raw.transactionId(), message, raw.correlationId(), raw.entityType(), entity);

        return EvidenceEvent.builder().eventId(ids.newEventId()).eventType(observation.type())
            .timing(new TimestampInfo(clock.now(), clock.clockSource(), Optional.empty(),
                Optional.of(clock.monotonicTimeNanos()), Optional.of(sequence.getAndIncrement())))
            .service(service.get()).execution(safe).operation(observation.operation())
            .attributes(sanitized.attributes()).provenance(source).relationships(observation.relationships())
            .eventCompleteness(missing.isEmpty() ? CompletenessStatus.COMPLETE : CompletenessStatus.PARTIAL)
            .missingFields(missing).build();
    }

    private Optional<String> tokenize(String value, String field, Set<String> missing) {
        if (tokenizer != null) {
            return Optional.of(tokenizer.tokenize(value));
        }
        if (strict.getAsBoolean()) {
            throw new IllegalStateException("Missing IdentifierTokenizer for " + field);
        }
        missing.add(field);
        return Optional.empty();
    }
}
