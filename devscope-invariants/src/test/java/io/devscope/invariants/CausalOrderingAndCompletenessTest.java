package io.devscope.invariants;

import io.devscope.api.evidence.ClockSource;
import io.devscope.api.evidence.EventType;
import io.devscope.api.evidence.EvidenceOrigin;
import io.devscope.api.evidence.OperationKind;
import io.devscope.api.evidence.Outcome;
import io.devscope.api.evidence.RelationshipType;
import io.devscope.api.invariant.ConsistencyModel;
import io.devscope.api.invariant.EnvironmentScope;
import io.devscope.api.invariant.EvaluationReasonCode;
import io.devscope.api.invariant.EvaluationStatus;
import io.devscope.api.invariant.Invariant;
import io.devscope.api.invariant.InvariantMetadata;
import io.devscope.api.invariant.OrderingRelation;
import io.devscope.api.invariant.Severity;
import io.devscope.core.time.FixedEvidenceClock;
import io.devscope.evidence.completeness.EvidenceCompleteness;
import io.devscope.evidence.model.AttributeValue;
import io.devscope.evidence.model.EvidenceBundle;
import io.devscope.evidence.model.EvidenceEvent;
import io.devscope.evidence.model.EvidenceProvenance;
import io.devscope.evidence.model.EvidenceRelationship;
import io.devscope.evidence.model.ExecutionContext;
import io.devscope.evidence.model.OperationInfo;
import io.devscope.evidence.model.ServiceIdentity;
import io.devscope.evidence.model.TimestampInfo;
import io.devscope.invariants.engine.DefaultInvariantRegistry;
import io.devscope.invariants.engine.EngineEvaluationSummary;
import io.devscope.invariants.engine.EvaluationEngineConfig;
import io.devscope.invariants.engine.InvariantEngine;
import io.devscope.invariants.families.StateTransitionInvariant;
import io.devscope.invariants.ordering.CausalOrderAnalyzer;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class CausalOrderingAndCompletenessTest {

    @Test
    void causalAndLocalSequenceOrderingAreSeparatedFromParentChildAndCorrelation() {
        Instant t = Instant.parse("2026-12-09T10:00:00Z");

        EvidenceEvent parent = event("p", "svc-a", "inst-1", t, 1L)
            .execution(ExecutionContext.builder().spanId("1111111111111111").build())
            .build();
        EvidenceEvent sibA = event("sib-a", "svc-a", null, t.plusMillis(20), null)
            .execution(ExecutionContext.builder().parentSpanId("1111111111111111").build())
            .relationship(EvidenceRelationship.of("p", RelationshipType.PARENT_CHILD))
            .build();
        EvidenceEvent sibB = event("sib-b", "svc-b", null, t.plusMillis(10), null)
            .execution(ExecutionContext.builder().parentSpanId("1111111111111111").build())
            .relationship(EvidenceRelationship.of("p", RelationshipType.PARENT_CHILD))
            .relationship(EvidenceRelationship.of("sib-a", RelationshipType.CORRELATED_WITH))
            .build();
        EvidenceEvent caused = event("caused", "svc-b", "inst-2", t.plusMillis(5), null)
            .relationship(EvidenceRelationship.of("sib-a", RelationshipType.CAUSED_BY))
            .build();
        EvidenceEvent seq1 = event("seq-1", "svc-a", "inst-1", t.plusMillis(30), 10L).build();
        EvidenceEvent seq2 = event("seq-2", "svc-a", "inst-1", t.plusMillis(25), 11L).build();
        EvidenceEvent otherInst = event("seq-other", "svc-a", "inst-2", t.plusMillis(1), 1L).build();

        CausalOrderAnalyzer analyzer = new CausalOrderAnalyzer(
            List.of(parent, sibA, sibB, caused, seq1, seq2, otherInst)
        );

        assertThat(analyzer.hasContradiction()).isFalse();
        assertThat(analyzer.compare("sib-a", "sib-b")).isEqualTo(OrderingRelation.PARTIAL_UNORDERED);
        assertThat(analyzer.compare("sib-a", "caused")).isEqualTo(OrderingRelation.KNOWN_CAUSAL_BEFORE);
        assertThat(analyzer.compare("caused", "sib-a")).isEqualTo(OrderingRelation.KNOWN_CAUSAL_AFTER);
        assertThat(analyzer.compare("seq-1", "seq-2")).isEqualTo(OrderingRelation.KNOWN_LOCAL_SEQUENCE_BEFORE);
        assertThat(analyzer.compare("seq-1", "seq-other")).isEqualTo(OrderingRelation.AMBIGUOUS);
    }

    @Test
    void detectsCausalCycleAndSequenceInversionAsContradictory() {
        Instant t = Instant.parse("2026-12-09T10:00:00Z");
        EvidenceEvent e1 = event("e1", "svc-a", "inst-1", t, 20L)
            .relationship(EvidenceRelationship.of("e2", RelationshipType.CAUSED_BY))
            .build();
        EvidenceEvent e2 = event("e2", "svc-a", "inst-1", t, 10L).build();

        CausalOrderAnalyzer analyzer = new CausalOrderAnalyzer(List.of(e1, e2));
        // e2 caused e1, and e2.sequenceNumber(10) < e1.sequenceNumber(20) -> consistent
        assertThat(analyzer.hasContradiction()).isFalse();

        // Causal cycle: c1 CAUSED_BY c2 and c2 CAUSED_BY c1 -> CONTRADICTORY
        EvidenceEvent c1 = event("c1", "svc-a", "inst-1", t, 1L)
            .relationship(EvidenceRelationship.of("c2", RelationshipType.CAUSED_BY))
            .build();
        EvidenceEvent c2 = event("c2", "svc-a", "inst-1", t, 2L)
            .relationship(EvidenceRelationship.of("c1", RelationshipType.CAUSED_BY))
            .build();
        CausalOrderAnalyzer cycleAnalyzer = new CausalOrderAnalyzer(List.of(c1, c2));
        assertThat(cycleAnalyzer.hasContradiction()).isTrue();
        assertThat(cycleAnalyzer.compare("c1", "c2")).isEqualTo(OrderingRelation.CONTRADICTORY);

        // Sequence inversion: b2 caused b1, yet b2.sequenceNumber(10) > b1.sequenceNumber(5) -> CONTRADICTORY
        EvidenceEvent bad1 = event("b1", "svc-a", "inst-1", t, 5L)
            .relationship(EvidenceRelationship.of("b2", RelationshipType.CAUSED_BY))
            .build();
        EvidenceEvent bad2 = event("b2", "svc-a", "inst-1", t, 10L).build();
        CausalOrderAnalyzer badAnalyzer = new CausalOrderAnalyzer(List.of(bad1, bad2));
        assertThat(badAnalyzer.hasContradiction()).isTrue();
        assertThat(badAnalyzer.compare("b2", "b1")).isEqualTo(OrderingRelation.CONTRADICTORY);
    }

    @Test
    void completenessGateHandlesLossSamplingEnvironmentAndContradictoryTx() {
        Instant now = Instant.parse("2026-12-09T10:00:00Z");
        InvariantMetadata testOnlyMeta = new InvariantMetadata(
            "owner", Severity.ERROR, Set.of(EnvironmentScope.TEST), ConsistencyModel.IMMEDIATE, Optional.empty()
        );
        Invariant rule = StateTransitionInvariant.builder()
            .id("wf.tx")
            .version("1.0.0")
            .description("desc")
            .metadata(testOnlyMeta)
            .entityType("wf")
            .allowedTransitions(Set.of(new StateTransitionInvariant.TransitionPair("A", "B")))
            .build();

        DefaultInvariantRegistry registry = new DefaultInvariantRegistry();
        registry.register(rule);

        AtomicInteger seq = new AtomicInteger(1);
        InvariantEngine strEngine = new InvariantEngine(
            EvaluationEngineConfig.defaults(),
            new FixedEvidenceClock(now),
            () -> "eval-" + seq.getAndIncrement()
        );

        EvidenceEvent validState = event("s1", "wf-svc", "i1", now, 1L)
            .eventType(EventType.DOMAIN_STATE_CHANGE)
            .execution(ExecutionContext.builder().entityType("wf").entityId("id-1").build())
            .attribute("previousState", AttributeValue.ofEnum("A"))
            .attribute("newState", AttributeValue.ofEnum("B"))
            .build();

        // 1. Environment restricted
        EvidenceBundle cleanBundle = new EvidenceBundle("1", "b1", now, List.of(validState), EvidenceCompleteness.builder().build());
        EngineEvaluationSummary envRestricted = strEngine.evaluate(cleanBundle, registry, EnvironmentScope.PRODUCTION_SAFE);
        assertThat(envRestricted.results().get(0).status()).isEqualTo(EvaluationStatus.NOT_EVALUATED);
        assertThat(envRestricted.results().get(0).reasonCode()).isEqualTo(EvaluationReasonCode.ENVIRONMENT_RESTRICTED);

        // 2. Dropped events -> INCONCLUSIVE (never assumed harmless)
        EvidenceBundle lossBundle = new EvidenceBundle(
            "1", "b2", now, List.of(validState),
            EvidenceCompleteness.builder().droppedEventCount(1).build()
        );
        EngineEvaluationSummary lossRes = strEngine.evaluate(lossBundle, registry, EnvironmentScope.TEST);
        assertThat(lossRes.results().get(0).status()).isEqualTo(EvaluationStatus.INCONCLUSIVE);
        assertThat(lossRes.results().get(0).reasonCode()).isEqualTo(EvaluationReasonCode.EVIDENCE_LOSS);

        // 3. Sampling applied -> INCONCLUSIVE
        EvidenceBundle sampledBundle = new EvidenceBundle(
            "1", "b3", now, List.of(validState),
            EvidenceCompleteness.builder().samplingApplied(true).build()
        );
        EngineEvaluationSummary sampledRes = strEngine.evaluate(sampledBundle, registry, EnvironmentScope.TEST);
        assertThat(sampledRes.results().get(0).status()).isEqualTo(EvaluationStatus.INCONCLUSIVE);
        assertThat(sampledRes.results().get(0).reasonCode()).isEqualTo(EvaluationReasonCode.SAMPLING_AFFECTS_REQUIREMENTS);

        // 4. Contradictory commit + rollback on same transaction -> CONTRADICTORY
        EvidenceEvent commit = event("tx-c", "wf-svc", "i1", now, 2L)
            .eventType(EventType.TRANSACTION_COMMIT)
            .execution(ExecutionContext.builder().transactionId("tx-9").build())
            .build();
        EvidenceEvent rollback = event("tx-r", "wf-svc", "i1", now, 3L)
            .eventType(EventType.TRANSACTION_ROLLBACK)
            .execution(ExecutionContext.builder().transactionId("tx-9").build())
            .build();
        EvidenceBundle contraBundle = new EvidenceBundle(
            "1", "b4", now, List.of(validState, commit, rollback),
            EvidenceCompleteness.builder().build()
        );
        EngineEvaluationSummary contraRes = strEngine.evaluate(contraBundle, registry, EnvironmentScope.TEST);
        assertThat(contraRes.aggregateStatus()).isEqualTo(EvaluationStatus.CONTRADICTORY);
        assertThat(contraRes.results().get(0).reasonCode()).isEqualTo(EvaluationReasonCode.CONTRADICTORY_TRANSACTION_OUTCOME);
    }

    private static EvidenceEvent.Builder event(String id, String svc, String inst, Instant ts, Long seq) {
        return EvidenceEvent.builder()
            .eventId(id)
            .eventType(EventType.SERVICE_OPERATION)
            .timing(new TimestampInfo(ts, ClockSource.SYSTEM, Optional.empty(), Optional.empty(), Optional.ofNullable(seq)))
            .service(new ServiceIdentity(svc, Optional.empty(), Optional.ofNullable(inst), Optional.empty()))
            .operation(new OperationInfo("op", OperationKind.INTERNAL, Outcome.SUCCESS))
            .provenance(EvidenceProvenance.direct(EvidenceOrigin.EXPLICIT_API, "test", "0.1"));
    }
}
