package io.devscope.spring.boot.autoconfigure.capture;

import io.devscope.api.capture.DevScopeClient;
import io.devscope.api.capture.BundleLifecycleListener;
import io.devscope.api.capture.BundleLifecycleEvent;
import io.devscope.api.capture.BundleAdmissionReceipt;
import io.devscope.api.capture.OperationRecorder;
import io.devscope.api.capture.StateChangeBuilder;
import io.devscope.api.capture.WorkflowScope;
import io.devscope.api.evidence.EventType;
import io.devscope.api.evidence.EvidenceOrigin;
import io.devscope.api.evidence.OperationKind;
import io.devscope.api.evidence.Outcome;
import io.devscope.core.id.IdGenerator;
import io.devscope.core.privacy.IdentifierTokenizer;
import io.devscope.core.privacy.RedactionPolicy;
import io.devscope.core.time.EvidenceClock;
import io.devscope.evidence.model.AttributeValue;
import io.devscope.evidence.model.EvidenceEvent;
import io.devscope.evidence.model.EvidenceProvenance;
import io.devscope.evidence.model.EvidenceRelationship;
import io.devscope.evidence.model.ExecutionContext;
import io.devscope.evidence.model.OperationInfo;
import io.devscope.evidence.model.ServiceIdentity;
import io.devscope.spring.boot.autoconfigure.config.DevScopeProperties;
import io.devscope.spring.boot.autoconfigure.context.ExecutionScopeHolder;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CompletionStage;

/**
 * Default {@link DevScopeClient} applying pre-queue redaction/tokenization, strict missing-key
 * protection (never storing raw identifiers when tokenization is configured without a key),
 * local sequence numbering, and fail-open submission to {@link AsyncBatchingEvidenceCollector}.
 */
public final class DefaultDevScopeClient implements DevScopeClient {

    private static final EvidenceProvenance NATIVE_SOURCE = EvidenceProvenance.direct(
        EvidenceOrigin.EXPLICIT_API, "devscope-spring-boot", "0.1.0-SNAPSHOT");

    private final AsyncBatchingEvidenceCollector collector;
    private final CanonicalEvidenceAdmission admission;
    private final WorkflowEvaluationHandler workflowEvaluationHandler;

    public DefaultDevScopeClient(
        DevScopeProperties properties,
        AsyncBatchingEvidenceCollector collector,
        RedactionPolicy redactionPolicy,
        IdentifierTokenizer identifierTokenizer,
        EvidenceClock clock,
        IdGenerator idGenerator,
        String serviceInstanceId
    ) {
        this(properties, collector, redactionPolicy, identifierTokenizer, clock, idGenerator,
            serviceInstanceId, null);
    }

    public DefaultDevScopeClient(
        DevScopeProperties properties,
        AsyncBatchingEvidenceCollector collector,
        RedactionPolicy redactionPolicy,
        IdentifierTokenizer identifierTokenizer,
        EvidenceClock clock,
        IdGenerator idGenerator,
        String serviceInstanceId,
        WorkflowEvaluationHandler workflowEvaluationHandler
    ) {
        Objects.requireNonNull(properties);
        Objects.requireNonNull(serviceInstanceId);
        this.collector = Objects.requireNonNull(collector);
        this.workflowEvaluationHandler = workflowEvaluationHandler;
        this.admission = new CanonicalEvidenceAdmission(collector, redactionPolicy, identifierTokenizer,
            () -> properties.getPrivacy().isTokenizeEntityId()
                || properties.getPrivacy().getTokenizedKeys().contains("entityId"),
            properties::isStrictTestMode, clock, idGenerator,
            () -> new ServiceIdentity(properties.getService().getName(),
                Optional.ofNullable(properties.getService().getVersion()), Optional.of(serviceInstanceId),
                Optional.ofNullable(properties.getService().getEnvironment())));
    }

    CanonicalEvidenceAdmission admission() {
        return admission;
    }

    @Override
    public boolean isEnabled() {
        return true;
    }

    @Override
    public StateChangeBuilder stateChange() {
        return new DefaultStateChangeBuilder();
    }

    @Override
    public WorkflowScope beginWorkflow(String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("workflow name must not be blank");
        }
        return new DefaultWorkflowScope(name);
    }

    @Override
    public OperationRecorder operation(String operationName) {
        return new DefaultOperationRecorder(operationName);
    }

    @Override
    public void addBundleLifecycleListener(BundleLifecycleListener listener) {
        collector.addBundleLifecycleListener(listener);
    }

    @Override
    public void removeBundleLifecycleListener(BundleLifecycleListener listener) {
        collector.removeBundleLifecycleListener(listener);
    }

    public boolean emitRawEvent(
        EventType eventType,
        String operationName,
        OperationKind kind,
        Outcome outcome,
        String entityType,
        String rawEntityId,
        Map<String, AttributeValue> rawAttributes,
        List<EvidenceRelationship> extraRelationships,
        Set<String> extraMissingFields
    ) {
        return emitRawEventReturningId(
            eventType,
            operationName,
            kind,
            outcome,
            entityType,
            rawEntityId,
            rawAttributes,
            extraRelationships,
            extraMissingFields
        ).isPresent();
    }

    /**
     * Emits an event and returns its event id when admission to the bounded collector succeeds.
     * The id is needed only for explicit causal links such as async handoffs; callers must not
     * interpret admission as persistence or durability.
     */
    public Optional<String> emitRawEventReturningId(
        EventType eventType,
        String operationName,
        OperationKind kind,
        Outcome outcome,
        String entityType,
        String rawEntityId,
        Map<String, AttributeValue> rawAttributes,
        List<EvidenceRelationship> extraRelationships,
        Set<String> extraMissingFields
    ) {
        return admission.submit(NATIVE_SOURCE, new CanonicalEvidenceAdmission.Observation(
            eventType, new OperationInfo(operationName, kind, outcome), currentContext(entityType, rawEntityId),
            rawAttributes, extraRelationships, extraMissingFields));
    }

    /** Emits an event and returns a future admission receipt for its containing bundle. */
    public CompletionStage<BundleAdmissionReceipt> emitRawEventWithAdmission(
        EventType eventType,
        String operationName,
        OperationKind kind,
        Outcome outcome,
        String entityType,
        String rawEntityId,
        Map<String, AttributeValue> rawAttributes,
        List<EvidenceRelationship> extraRelationships,
        Set<String> extraMissingFields
    ) {
        return admission.submitWithReceipt(NATIVE_SOURCE, new CanonicalEvidenceAdmission.Observation(
            eventType, new OperationInfo(operationName, kind, outcome), currentContext(entityType, rawEntityId),
            rawAttributes, extraRelationships, extraMissingFields));
    }

    private static ExecutionContext currentContext(String entityType, String entityId) {
        ExecutionContext.Builder context = ExecutionContext.builder().entityType(entityType).entityId(entityId);
        ExecutionScopeHolder.currentScope().ifPresent(scope -> {
            scope.traceId().ifPresent(context::traceId);
            scope.spanId().ifPresent(context::spanId);
            scope.parentSpanId().ifPresent(context::parentSpanId);
            scope.correlationId().ifPresent(context::correlationId);
        });
        ExecutionScopeHolder.currentTransaction().ifPresent(tx -> context.transactionId(tx.transactionId()));
        return context.build();
    }

    private final class DefaultStateChangeBuilder implements StateChangeBuilder {
        private String entityType;
        private String entityId;
        private String operationName = "unknown";
        private final Map<String, AttributeValue> attrs = new TreeMap<>();

        @Override public StateChangeBuilder entityType(String entityType) {
            this.entityType = entityType;
            return this;
        }

        @Override public StateChangeBuilder entityId(String entityId) {
            this.entityId = entityId;
            return this;
        }

        @Override public StateChangeBuilder previousState(String previousState) {
            if (previousState != null) {
                this.attrs.put("previousState", AttributeValue.ofEnum(previousState));
            }
            return this;
        }

        @Override public StateChangeBuilder newState(String newState) {
            if (newState != null) {
                this.attrs.put("newState", AttributeValue.ofEnum(newState));
            }
            return this;
        }

        @Override public StateChangeBuilder operation(String operationName) {
            if (operationName != null && !operationName.isBlank()) {
                this.operationName = operationName;
            }
            return this;
        }

        @Override public StateChangeBuilder exceptionFlag(String flag) {
            if (flag != null && !flag.isBlank()) {
                this.attrs.put("exceptionFlag", AttributeValue.ofEnum(flag));
            }
            return this;
        }

        @Override public StateChangeBuilder attribute(String key, String value) {
            if (key != null && value != null) {
                this.attrs.put(key, AttributeValue.ofString(value));
            }
            return this;
        }

        @Override public StateChangeBuilder attribute(String key, long value) {
            if (key != null) {
                this.attrs.put(key, AttributeValue.ofInteger(value));
            }
            return this;
        }

        @Override public StateChangeBuilder attribute(String key, boolean value) {
            if (key != null) {
                this.attrs.put(key, AttributeValue.ofBoolean(value));
            }
            return this;
        }

        @Override public void record() {
            emitRawEvent(
                EventType.DOMAIN_STATE_CHANGE,
                operationName,
                OperationKind.INTERNAL,
                Outcome.SUCCESS,
                entityType,
                entityId,
                attrs,
                List.of(),
                Set.of()
            );
        }

        @Override public CompletionStage<BundleAdmissionReceipt> recordWithReceipt() {
            return emitRawEventWithAdmission(EventType.DOMAIN_STATE_CHANGE, operationName,
                OperationKind.INTERNAL, Outcome.SUCCESS, entityType, entityId, attrs,
                List.of(), Set.of());
        }
    }

    private final class DefaultOperationRecorder implements OperationRecorder {
        private final String operationName;
        private OperationKind kind = OperationKind.INTERNAL;
        private Outcome outcome = Outcome.SUCCESS;
        private String entityType;
        private String entityId;
        private final Map<String, AttributeValue> attrs = new TreeMap<>();

        private DefaultOperationRecorder(String operationName) {
            this.operationName = (operationName == null || operationName.isBlank()) ? "unknown" : operationName;
        }

        @Override public OperationRecorder kind(OperationKind kind) {
            if (kind != null) {
                this.kind = kind;
            }
            return this;
        }

        @Override public OperationRecorder outcome(Outcome outcome) {
            if (outcome != null) {
                this.outcome = outcome;
            }
            return this;
        }

        @Override public OperationRecorder entityType(String entityType) {
            this.entityType = entityType;
            return this;
        }

        @Override public OperationRecorder entityId(String entityId) {
            this.entityId = entityId;
            return this;
        }

        @Override public OperationRecorder attribute(String key, String value) {
            if (key != null && value != null) {
                this.attrs.put(key, AttributeValue.ofString(value));
            }
            return this;
        }

        @Override public OperationRecorder attribute(String key, long value) {
            if (key != null) {
                this.attrs.put(key, AttributeValue.ofInteger(value));
            }
            return this;
        }

        @Override public OperationRecorder attribute(String key, boolean value) {
            if (key != null) {
                this.attrs.put(key, AttributeValue.ofBoolean(value));
            }
            return this;
        }

        @Override public void record() {
            emitRawEvent(
                EventType.SERVICE_OPERATION,
                operationName,
                kind,
                outcome,
                entityType,
                entityId,
                attrs,
                List.of(),
                Set.of()
            );
        }

        @Override public CompletionStage<BundleAdmissionReceipt> recordWithReceipt() {
            return emitRawEventWithAdmission(EventType.SERVICE_OPERATION, operationName, kind,
                outcome, entityType, entityId, attrs, List.of(), Set.of());
        }
    }

    private final class DefaultWorkflowScope implements WorkflowScope {
        private final String name;
        private final List<CanonicalEvidenceAdmission.Observation> observations = new java.util.ArrayList<>();
        private boolean complete;
        private boolean abandoned;

        private DefaultWorkflowScope(String name) {
            this.name = name;
        }

        @Override
        public StateChangeBuilder stateChange() {
            ensureOpen();
            return new WorkflowStateChangeBuilder(this);
        }

        private void add(CanonicalEvidenceAdmission.Observation observation) {
            ensureOpen();
            observations.add(observation);
        }

        @Override
        public synchronized void complete() {
            ensureOpen();
            if (observations.isEmpty()) {
                abandoned = true;
                return;
            }
            List<EvidenceEvent> events = new java.util.ArrayList<>(observations.size());
            try {
                for (CanonicalEvidenceAdmission.Observation observation : observations) {
                    events.add(admission.normalize(NATIVE_SOURCE, observation));
                }
            } catch (RuntimeException ex) {
                abandoned = true;
                return;
            }
            if (collector.submitWorkflow(events, event -> {
                if (event.phase() == BundleLifecycleEvent.Phase.PERSISTED
                    && workflowEvaluationHandler != null) {
                    workflowEvaluationHandler.onPersisted(event.bundleId());
                }
            })) {
                complete = true;
            } else {
                abandoned = true;
            }
        }

        @Override
        public synchronized boolean isComplete() {
            return complete;
        }

        @Override
        public synchronized void close() {
            if (!complete) {
                abandoned = true;
            }
        }

        private void ensureOpen() {
            if (complete || abandoned) {
                throw new IllegalStateException("workflow scope is no longer open: " + name);
            }
        }
    }

    private final class WorkflowStateChangeBuilder implements StateChangeBuilder {
        private final DefaultWorkflowScope scope;
        private String entityType;
        private String entityId;
        private String operationName = "unknown";
        private String previousState;
        private String newState;
        private final Map<String, AttributeValue> attrs = new TreeMap<>();

        private WorkflowStateChangeBuilder(DefaultWorkflowScope scope) {
            this.scope = scope;
        }

        @Override public StateChangeBuilder entityType(String value) { entityType = value; return this; }
        @Override public StateChangeBuilder entityId(String value) { entityId = value; return this; }
        @Override public StateChangeBuilder previousState(String value) { previousState = value; return this; }
        @Override public StateChangeBuilder newState(String value) { newState = value; return this; }
        @Override public StateChangeBuilder operation(String value) { if (value != null && !value.isBlank()) operationName = value; return this; }
        @Override public StateChangeBuilder exceptionFlag(String value) { if (value != null && !value.isBlank()) attrs.put("exceptionFlag", AttributeValue.ofEnum(value)); return this; }
        @Override public StateChangeBuilder attribute(String key, String value) { if (key != null && value != null) attrs.put(key, AttributeValue.ofString(value)); return this; }
        @Override public StateChangeBuilder attribute(String key, long value) { if (key != null) attrs.put(key, AttributeValue.ofInteger(value)); return this; }
        @Override public StateChangeBuilder attribute(String key, boolean value) { if (key != null) attrs.put(key, AttributeValue.ofBoolean(value)); return this; }

        @Override
        public void record() {
            if (previousState != null) attrs.put("previousState", AttributeValue.ofString(previousState));
            if (newState != null) attrs.put("newState", AttributeValue.ofString(newState));
            scope.add(new CanonicalEvidenceAdmission.Observation(
                EventType.DOMAIN_STATE_CHANGE,
                new OperationInfo(operationName, OperationKind.INTERNAL, Outcome.SUCCESS),
                currentContext(entityType, entityId), attrs, List.of(), Set.of()));
        }
    }
}
