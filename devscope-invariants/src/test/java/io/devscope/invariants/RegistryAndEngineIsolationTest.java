package io.devscope.invariants;

import io.devscope.api.evidence.ClockSource;
import io.devscope.api.evidence.EventType;
import io.devscope.api.evidence.EvidenceOrigin;
import io.devscope.api.evidence.OperationKind;
import io.devscope.api.evidence.Outcome;
import io.devscope.api.invariant.ConsistencyModel;
import io.devscope.api.invariant.EnvironmentScope;
import io.devscope.api.invariant.EvaluationReasonCode;
import io.devscope.api.invariant.EvaluationStatus;
import io.devscope.api.invariant.EvidenceRequirements;
import io.devscope.api.invariant.Invariant;
import io.devscope.api.invariant.InvariantEvaluationContext;
import io.devscope.api.invariant.InvariantEvaluationResult;
import io.devscope.api.invariant.InvariantMetadata;
import io.devscope.api.invariant.Severity;
import io.devscope.core.id.IdGenerator;
import io.devscope.core.time.FixedEvidenceClock;
import io.devscope.evidence.codec.CanonicalJsonEvidenceCodec;
import io.devscope.evidence.completeness.EvidenceCompleteness;
import io.devscope.evidence.model.AttributeValue;
import io.devscope.evidence.model.EvidenceBundle;
import io.devscope.evidence.model.EvidenceEvent;
import io.devscope.evidence.model.EvidenceProvenance;
import io.devscope.evidence.model.ExecutionContext;
import io.devscope.evidence.model.OperationInfo;
import io.devscope.evidence.model.ServiceIdentity;
import io.devscope.evidence.model.TimestampInfo;
import io.devscope.invariants.engine.DefaultInvariantRegistry;
import io.devscope.invariants.engine.EngineEvaluationSummary;
import io.devscope.invariants.engine.EvaluationEngineConfig;
import io.devscope.invariants.engine.InvariantEngine;
import io.devscope.invariants.families.StateTransitionInvariant;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RegistryAndEngineIsolationTest {

    @Test
    void registryEnforcesValidationUniquenessAndSnapshotIsolation() {
        DefaultInvariantRegistry registry = new DefaultInvariantRegistry();
        InvariantMetadata meta = new InvariantMetadata(
            "platform-team", Severity.ERROR, Set.of(EnvironmentScope.TEST), ConsistencyModel.IMMEDIATE, Optional.empty()
        );

        Invariant v1 = StateTransitionInvariant.builder()
            .id("workflow.transition")
            .version("1.0.0")
            .description("Allowed workflow transitions")
            .metadata(meta)
            .entityType("workflow")
            .allowedTransitions(Set.of(new StateTransitionInvariant.TransitionPair("NEW", "DONE")))
            .build();

        Invariant v2 = StateTransitionInvariant.builder()
            .id("workflow.transition")
            .version("2.0.0")
            .description("Allowed workflow transitions v2")
            .metadata(meta)
            .entityType("workflow")
            .allowedTransitions(Set.of(new StateTransitionInvariant.TransitionPair("NEW", "DONE")))
            .build();

        registry.register(v1);
        registry.register(v2);

        assertThat(registry.descriptors()).hasSize(2);
        assertThat(registry.find("workflow.transition", "1.0.0")).contains(v1);
        assertThat(registry.find("workflow.transition", "2.0.0")).contains(v2);

        assertThatThrownBy(() -> registry.register(v1))
            .isInstanceOf(IllegalStateException.class);

        assertThatThrownBy(() -> new InvariantMetadata(
            "owner", Severity.ERROR, Set.of(EnvironmentScope.TEST), ConsistencyModel.EVENTUALLY_CONSISTENT, Optional.empty()
        )).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void throwingInvariantIsIsolatedAndDoesNotHideOtherViolations() {
        InvariantMetadata meta = new InvariantMetadata(
            "platform-team", Severity.ERROR, Set.of(EnvironmentScope.TEST), ConsistencyModel.IMMEDIATE, Optional.empty()
        );

        Invariant throwingRule = new Invariant() {
            @Override public String id() { return "broken.rule"; }
            @Override public String version() { return "1.0.0"; }
            @Override public String description() { return "Throws runtime exception"; }
            @Override public InvariantMetadata metadata() { return meta; }
            @Override public EvidenceRequirements requirements() { return EvidenceRequirements.builder().build(); }
            @Override public List<InvariantEvaluationResult> evaluate(InvariantEvaluationContext ctx) {
                throw new IllegalStateException("secret\ncontrol-char-sanitized");
            }
        };

        Invariant transitionRule = StateTransitionInvariant.builder()
            .id("workflow.transition")
            .version("1.0.0")
            .description("Allowed workflow transitions")
            .metadata(meta)
            .entityType("workflow")
            .allowedTransitions(Set.of(new StateTransitionInvariant.TransitionPair("NEW", "DONE")))
            .build();

        DefaultInvariantRegistry registry = new DefaultInvariantRegistry();
        registry.register(throwingRule);
        registry.register(transitionRule);

        Instant now = Instant.parse("2026-12-09T10:00:00Z");
        EvidenceBundle bundle = new EvidenceBundle(
            "1", "b-1", now,
            List.of(stateChangeEvent("evt-1", "workflow", "w-1", "NEW", "BAD_STATE", now)),
            EvidenceCompleteness.builder().build()
        );

        InvariantEngine engine = new InvariantEngine(
            EvaluationEngineConfig.defaults(),
            new FixedEvidenceClock(now),
            sequentialIds()
        );

        EngineEvaluationSummary summary = engine.evaluate(bundle, registry, EnvironmentScope.TEST);
        assertThat(summary.aggregateStatus()).isEqualTo(EvaluationStatus.VIOLATED);
        assertThat(summary.results()).hasSize(2);
        assertThat(summary.results().get(0).status()).isEqualTo(EvaluationStatus.NOT_EVALUATED);
        assertThat(summary.results().get(0).reasonCode()).isEqualTo(EvaluationReasonCode.EVALUATOR_ERROR);
        assertThat(summary.results().get(0).explanation()).doesNotContain("\n");
        assertThat(summary.results().get(1).status()).isEqualTo(EvaluationStatus.VIOLATED);

        InvariantEngine strictEngine = new InvariantEngine(
            EvaluationEngineConfig.strictTestMode(),
            new FixedEvidenceClock(now),
            sequentialIds()
        );
        assertThatThrownBy(() -> strictEngine.evaluate(bundle, registry, EnvironmentScope.TEST))
            .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void deterministicReplayProducesIdenticalResultsFromCanonicalJson() {
        InvariantMetadata meta = new InvariantMetadata(
            "platform-team", Severity.ERROR, Set.of(EnvironmentScope.TEST), ConsistencyModel.IMMEDIATE, Optional.empty()
        );
        Invariant rule = StateTransitionInvariant.builder()
            .id("workflow.transition")
            .version("1.0.0")
            .description("Allowed workflow transitions")
            .metadata(meta)
            .entityType("workflow")
            .allowedTransitions(Set.of(new StateTransitionInvariant.TransitionPair("NEW", "DONE")))
            .build();

        DefaultInvariantRegistry registry = new DefaultInvariantRegistry();
        registry.register(rule);

        Instant now = Instant.parse("2026-12-09T10:00:00Z");
        EvidenceBundle original = new EvidenceBundle(
            "1", "b-replay", now,
            List.of(stateChangeEvent("evt-1", "workflow", "w-1", "NEW", "DONE", now)),
            EvidenceCompleteness.builder().build()
        );

        CanonicalJsonEvidenceCodec codec = new CanonicalJsonEvidenceCodec();
        String json = codec.serializeBundle(original);

        InvariantEngine engine1 = new InvariantEngine(EvaluationEngineConfig.defaults(), new FixedEvidenceClock(now), sequentialIds());
        InvariantEngine engine2 = new InvariantEngine(EvaluationEngineConfig.defaults(), new FixedEvidenceClock(now), sequentialIds());

        EngineEvaluationSummary run1 = engine1.evaluate(codec.deserializeBundle(json), registry, EnvironmentScope.TEST);
        EngineEvaluationSummary run2 = engine2.evaluate(codec.deserializeBundle(json), registry, EnvironmentScope.TEST);

        assertThat(run1).isEqualTo(run2);
        assertThat(run1.aggregateStatus()).isEqualTo(EvaluationStatus.SATISFIED);
    }

    private static IdGenerator sequentialIds() {
        AtomicInteger seq = new AtomicInteger(1);
        return () -> "eval-" + seq.getAndIncrement();
    }

    private static EvidenceEvent stateChangeEvent(
        String id, String entityType, String entityId, String from, String to, Instant ts
    ) {
        return EvidenceEvent.builder()
            .eventId(id)
            .eventType(EventType.DOMAIN_STATE_CHANGE)
            .timing(TimestampInfo.of(ts, ClockSource.SYSTEM))
            .service(ServiceIdentity.of("svc"))
            .execution(ExecutionContext.builder().entityType(entityType).entityId(entityId).build())
            .operation(new OperationInfo("apply", OperationKind.INTERNAL, Outcome.SUCCESS))
            .attribute("previousState", AttributeValue.ofEnum(from))
            .attribute("newState", AttributeValue.ofEnum(to))
            .provenance(EvidenceProvenance.direct(EvidenceOrigin.EXPLICIT_API, "test", "0.1"))
            .build();
    }
}
