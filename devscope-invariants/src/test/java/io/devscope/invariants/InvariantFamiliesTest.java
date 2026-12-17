package io.devscope.invariants;

import io.devscope.api.evidence.ClockSource;
import io.devscope.api.evidence.EventType;
import io.devscope.api.evidence.EvidenceOrigin;
import io.devscope.api.evidence.OperationKind;
import io.devscope.api.evidence.Outcome;
import io.devscope.api.evidence.RelationshipType;
import io.devscope.api.invariant.ConsistencyModel;
import io.devscope.api.invariant.EnvironmentScope;
import io.devscope.api.invariant.EvaluationBoundary;
import io.devscope.api.invariant.EvaluationReasonCode;
import io.devscope.api.invariant.EvaluationStatus;
import io.devscope.api.invariant.GraceWindowBasis;
import io.devscope.api.invariant.GraceWindowPolicy;
import io.devscope.api.invariant.InvariantMetadata;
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
import io.devscope.invariants.families.CounterReconciliationInvariant;
import io.devscope.invariants.families.EventStateConsistencyInvariant;
import io.devscope.invariants.families.RequiredPredecessorInvariant;
import io.devscope.invariants.families.StateTransitionInvariant;
import io.devscope.invariants.families.UniquenessInvariant;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class InvariantFamiliesTest {

    private static final InvariantMetadata TEST_META = new InvariantMetadata(
        "qa", Severity.ERROR, Set.of(EnvironmentScope.TEST), ConsistencyModel.IMMEDIATE, Optional.empty()
    );

    private static InvariantEngine newEngine(Instant now) {
        AtomicInteger seq = new AtomicInteger(1);
        return new InvariantEngine(
            EvaluationEngineConfig.defaults(),
            new FixedEvidenceClock(now),
            () -> "eval-" + seq.getAndIncrement()
        );
    }

    @Test
    void stateTransitionHandlesExceptionsPerOccurrenceWithoutHidingViolations() {
        StateTransitionInvariant inv = StateTransitionInvariant.builder()
            .id("entity.state")
            .version("1.0.0")
            .description("Allowed transitions")
            .metadata(TEST_META)
            .entityType("item")
            .allowedTransitions(Set.of(new StateTransitionInvariant.TransitionPair("INIT", "ACTIVE")))
            .allowedExceptions(Set.of("ADMIN_OVERRIDE"))
            .boundary(EvaluationBoundary.TRANSACTION_COMMIT)
            .build();

        DefaultInvariantRegistry reg = new DefaultInvariantRegistry();
        reg.register(inv);

        Instant now = Instant.parse("2026-12-09T10:00:00Z");
        EvidenceEvent tx1Commit = txEvent("tx1-c", EventType.TRANSACTION_COMMIT, "tx-1", Outcome.SUCCESS, now);
        EvidenceEvent tx2Commit = txEvent("tx2-c", EventType.TRANSACTION_COMMIT, "tx-2", Outcome.SUCCESS, now);

        EvidenceEvent excepted = stateEvent("e1", "item", "i-1", "INIT", "ARCHIVED", "tx-1", now)
            .attribute("exceptionFlag", AttributeValue.ofEnum("ADMIN_OVERRIDE"))
            .build();
        EvidenceEvent violated = stateEvent("e2", "item", "i-2", "INIT", "ARCHIVED", "tx-2", now).build();
        EvidenceEvent unknownTx = stateEvent("e3", "item", "i-3", "INIT", "ACTIVE", "tx-unknown", now).build();

        EvidenceBundle bundle = new EvidenceBundle(
            "1", "b-st", now,
            List.of(tx1Commit, tx2Commit, excepted, violated, unknownTx),
            EvidenceCompleteness.builder().build()
        );

        EngineEvaluationSummary summary = newEngine(now).evaluate(bundle, reg, EnvironmentScope.TEST);
        assertThat(summary.aggregateStatus()).isEqualTo(EvaluationStatus.VIOLATED);
        assertThat(summary.results()).hasSize(3);
        assertThat(summary.results().get(0).status()).isEqualTo(EvaluationStatus.NOT_EVALUATED);
        assertThat(summary.results().get(0).reasonCode()).isEqualTo(EvaluationReasonCode.EXPLICIT_EXCEPTION);
        assertThat(summary.results().get(1).status()).isEqualTo(EvaluationStatus.VIOLATED);
        assertThat(summary.results().get(2).status()).isEqualTo(EvaluationStatus.INCONCLUSIVE);
        assertThat(summary.results().get(2).reasonCode()).isEqualTo(EvaluationReasonCode.UNKNOWN_TRANSACTION_OUTCOME);
    }

    @Test
    void requiredPredecessorRejectsLaterPredecessorAndEvaluatesTargetsIndependently() {
        RequiredPredecessorInvariant inv = RequiredPredecessorInvariant.builder()
            .id("entity.predecessor")
            .version("1.0.0")
            .description("FINALIZED requires STARTED before it")
            .metadata(TEST_META)
            .entityType("job")
            .targetState("FINALIZED")
            .requiredPredecessorState("STARTED")
            .build();

        DefaultInvariantRegistry reg = new DefaultInvariantRegistry();
        reg.register(inv);

        Instant now = Instant.parse("2026-12-09T10:00:00Z");
        // Target 1 on job-1: has STARTED causally before FINALIZED -> SATISFIED
        EvidenceEvent started1 = stateEvent("s1", "job", "job-1", "CREATED", "STARTED", null, now).build();
        EvidenceEvent target1 = stateEvent("t1", "job", "job-1", "STARTED", "FINALIZED", null, now)
            .relationship(EvidenceRelationship.of("s1", RelationshipType.CAUSED_BY))
            .build();

        // Target 2 on job-2: STARTED happens AFTER FINALIZED -> VIOLATED!
        EvidenceEvent target2 = stateEvent("t2", "job", "job-2", "CREATED", "FINALIZED", null, now).build();
        EvidenceEvent startedAfter = stateEvent("s2", "job", "job-2", "FINALIZED", "STARTED", null, now)
            .relationship(EvidenceRelationship.of("t2", RelationshipType.CAUSED_BY))
            .build();

        EvidenceBundle bundle = new EvidenceBundle(
            "1", "b-pred", now,
            List.of(started1, target1, target2, startedAfter),
            EvidenceCompleteness.builder().build()
        );

        EngineEvaluationSummary summary = newEngine(now).evaluate(bundle, reg, EnvironmentScope.TEST);
        assertThat(summary.aggregateStatus()).isEqualTo(EvaluationStatus.VIOLATED);
        assertThat(summary.results()).hasSize(2);
        assertThat(summary.results().get(0).status()).isEqualTo(EvaluationStatus.SATISFIED);
        assertThat(summary.results().get(1).status()).isEqualTo(EvaluationStatus.VIOLATED);
    }

    @Test
    void requiredPredecessorDistinguishesMissingCompleteHistoryFromEvidenceLoss() {
        RequiredPredecessorInvariant inv = RequiredPredecessorInvariant.builder()
            .id("entity.predecessor.missing")
            .version("1.0.0")
            .description("FINALIZED requires STARTED")
            .metadata(TEST_META)
            .entityType("job")
            .targetState("FINALIZED")
            .requiredPredecessorState("STARTED")
            .build();
        DefaultInvariantRegistry reg = new DefaultInvariantRegistry();
        reg.register(inv);
        Instant now = Instant.parse("2026-12-09T10:00:00Z");
        EvidenceEvent target = stateEvent("missing-target", "job", "job-missing",
            "CREATED", "FINALIZED", null, now).build();

        EvidenceBundle completeHistory = new EvidenceBundle(
            "1", "b-pred-missing-complete", now, List.of(target), EvidenceCompleteness.builder().build());
        EngineEvaluationSummary violated = newEngine(now).evaluate(
            completeHistory, reg, EnvironmentScope.TEST);
        assertThat(violated.aggregateStatus()).isEqualTo(EvaluationStatus.VIOLATED);

        EvidenceBundle incompleteHistory = new EvidenceBundle(
            "1", "b-pred-missing-incomplete", now, List.of(target),
            EvidenceCompleteness.builder().droppedEventCount(1).build());
        EngineEvaluationSummary inconclusive = newEngine(now).evaluate(
            incompleteHistory, reg, EnvironmentScope.TEST);
        assertThat(inconclusive.aggregateStatus()).isEqualTo(EvaluationStatus.INCONCLUSIVE);
        assertThat(inconclusive.results().get(0).reasonCode())
            .isEqualTo(EvaluationReasonCode.EVIDENCE_LOSS);
    }

    @Test
    void counterReconciliationPreservesRepeatedChildrenAndChecksPopulationCompleteness() {
        CounterReconciliationInvariant inv = CounterReconciliationInvariant.builder()
            .id("counter.sum")
            .version("1.0.0")
            .description("Stored total equals sum of child quantities")
            .metadata(TEST_META)
            .parentEntityType("parent_record")
            .storedCounterAttribute("total_allocated")
            .populationKeyAttribute("group_key")
            .expectedChildCountAttribute("expected_children")
            .childEntityType("child_record")
            .childAmountAttribute("allocated_qty")
            .aggregation(CounterReconciliationInvariant.Aggregation.SUM)
            .build();

        DefaultInvariantRegistry reg = new DefaultInvariantRegistry();
        reg.register(inv);

        Instant now = Instant.parse("2026-12-09T10:00:00Z");
        EvidenceEvent parent = EvidenceEvent.builder()
            .eventId("p1")
            .eventType(EventType.DOMAIN_STATE_CHANGE)
            .timing(TimestampInfo.of(now, ClockSource.SYSTEM))
            .service(ServiceIdentity.of("svc"))
            .execution(ExecutionContext.builder().entityType("parent_record").entityId("pr-1").build())
            .operation(new OperationInfo("check", OperationKind.INTERNAL, Outcome.SUCCESS))
            .attribute("total_allocated", AttributeValue.ofDecimal(new BigDecimal("10")))
            .attribute("group_key", AttributeValue.ofString("g-1"))
            .attribute("expected_children", AttributeValue.ofInteger(2L))
            .provenance(EvidenceProvenance.direct(EvidenceOrigin.EXPLICIT_API, "test", "0.1"))
            .build();

        EvidenceEvent child1 = EvidenceEvent.builder()
            .eventId("c1")
            .eventType(EventType.DOMAIN_STATE_CHANGE)
            .timing(TimestampInfo.of(now, ClockSource.SYSTEM))
            .service(ServiceIdentity.of("svc"))
            .execution(ExecutionContext.builder().entityType("child_record").entityId("cr-1").build())
            .operation(new OperationInfo("alloc", OperationKind.INTERNAL, Outcome.SUCCESS))
            .attribute("group_key", AttributeValue.ofString("g-1"))
            .attribute("allocated_qty", AttributeValue.ofDecimal(new BigDecimal("5")))
            .provenance(EvidenceProvenance.direct(EvidenceOrigin.EXPLICIT_API, "test", "0.1"))
            .build();

        // Repeated operation with distinct eventId c2 (not collapsed): total 5 + 5 = 10 -> SATISFIED
        EvidenceEvent child2 = EvidenceEvent.builder()
            .eventId("c2")
            .eventType(EventType.DOMAIN_STATE_CHANGE)
            .timing(TimestampInfo.of(now, ClockSource.SYSTEM))
            .service(ServiceIdentity.of("svc"))
            .execution(ExecutionContext.builder().entityType("child_record").entityId("cr-2").build())
            .operation(new OperationInfo("alloc", OperationKind.INTERNAL, Outcome.SUCCESS))
            .attribute("group_key", AttributeValue.ofString("g-1"))
            .attribute("allocated_qty", AttributeValue.ofDecimal(new BigDecimal("5")))
            .provenance(EvidenceProvenance.direct(EvidenceOrigin.EXPLICIT_API, "test", "0.1"))
            .build();

        EvidenceBundle okBundle = new EvidenceBundle(
            "1", "b-rec-ok", now, List.of(parent, child1, child2), EvidenceCompleteness.builder().build()
        );
        assertThat(newEngine(now).evaluate(okBundle, reg, EnvironmentScope.TEST).aggregateStatus())
            .isEqualTo(EvaluationStatus.SATISFIED);

        // Missing 1 child when expected_children = 2 -> INCONCLUSIVE (POPULATION_INCOMPLETE)
        EvidenceBundle incompleteBundle = new EvidenceBundle(
            "1", "b-rec-inc", now, List.of(parent, child1), EvidenceCompleteness.builder().build()
        );
        EngineEvaluationSummary incSummary = newEngine(now).evaluate(incompleteBundle, reg, EnvironmentScope.TEST);
        assertThat(incSummary.aggregateStatus()).isEqualTo(EvaluationStatus.INCONCLUSIVE);
        assertThat(incSummary.results().get(0).reasonCode()).isEqualTo(EvaluationReasonCode.POPULATION_INCOMPLETE);

        EvidenceEvent mismatchedParent = EvidenceEvent.builder()
            .eventId("p-mismatch")
            .eventType(EventType.DOMAIN_STATE_CHANGE)
            .timing(TimestampInfo.of(now, ClockSource.SYSTEM))
            .service(ServiceIdentity.of("svc"))
            .execution(ExecutionContext.builder().entityType("parent_record").entityId("pr-2").build())
            .operation(new OperationInfo("check", OperationKind.INTERNAL, Outcome.SUCCESS))
            .attribute("total_allocated", AttributeValue.ofDecimal(new BigDecimal("11")))
            .attribute("group_key", AttributeValue.ofString("g-2"))
            .attribute("expected_children", AttributeValue.ofInteger(2L))
            .provenance(EvidenceProvenance.direct(EvidenceOrigin.EXPLICIT_API, "test", "0.1"))
            .build();
        EvidenceEvent mismatchChild1 = stateEvent("mc1", "child_record", "mcr-1", "NEW", "ACTIVE", null, now)
            .attribute("group_key", AttributeValue.ofString("g-2"))
            .attribute("allocated_qty", AttributeValue.ofDecimal(new BigDecimal("5")))
            .build();
        EvidenceEvent mismatchChild2 = stateEvent("mc2", "child_record", "mcr-2", "NEW", "ACTIVE", null, now)
            .attribute("group_key", AttributeValue.ofString("g-2"))
            .attribute("allocated_qty", AttributeValue.ofDecimal(new BigDecimal("5")))
            .build();
        EvidenceBundle mismatchBundle = new EvidenceBundle(
            "1", "b-rec-mismatch", now,
            List.of(mismatchedParent, mismatchChild1, mismatchChild2), EvidenceCompleteness.builder().build());
        EngineEvaluationSummary mismatchSummary = newEngine(now).evaluate(
            mismatchBundle, reg, EnvironmentScope.TEST);
        assertThat(mismatchSummary.aggregateStatus()).isEqualTo(EvaluationStatus.VIOLATED);
        assertThat(mismatchSummary.results().get(0).reasonCode())
            .isEqualTo(EvaluationReasonCode.PREDICATE_VIOLATED);
    }

    @Test
    void counterCountMismatchWithCompletePopulationIsViolated() {
        CounterReconciliationInvariant inv = CounterReconciliationInvariant.builder()
            .id("counter.count")
            .version("1.0.0")
            .description("Stored item count equals complete child population")
            .metadata(TEST_META)
            .parentEntityType("order")
            .storedCounterAttribute("item_count")
            .populationKeyAttribute("order_id")
            .expectedChildCountAttribute("expected_items")
            .childEntityType("order_item")
            .aggregation(CounterReconciliationInvariant.Aggregation.COUNT)
            .build();
        DefaultInvariantRegistry reg = new DefaultInvariantRegistry();
        reg.register(inv);
        Instant now = Instant.parse("2026-12-09T10:00:00Z");
        EvidenceEvent parent = EvidenceEvent.builder()
            .eventId("order-parent")
            .eventType(EventType.DOMAIN_STATE_CHANGE)
            .timing(TimestampInfo.of(now, ClockSource.SYSTEM))
            .service(ServiceIdentity.of("orders"))
            .execution(ExecutionContext.builder().entityType("order").entityId("order-42").build())
            .operation(new OperationInfo("order.finalize", OperationKind.INTERNAL, Outcome.SUCCESS))
            .attribute("item_count", AttributeValue.ofInteger(3L))
            .attribute("order_id", AttributeValue.ofString("order-42"))
            .attribute("expected_items", AttributeValue.ofInteger(2L))
            .provenance(EvidenceProvenance.direct(EvidenceOrigin.EXPLICIT_API, "test", "0.1"))
            .build();
        EvidenceEvent itemOne = stateEvent("item-1", "order_item", "item-1", "NEW", "OBSERVED", null, now)
            .attribute("order_id", AttributeValue.ofString("order-42")).build();
        EvidenceEvent itemTwo = stateEvent("item-2", "order_item", "item-2", "NEW", "OBSERVED", null, now)
            .attribute("order_id", AttributeValue.ofString("order-42")).build();
        EvidenceBundle bundle = new EvidenceBundle(
            "1", "b-count-mismatch", now, List.of(parent, itemOne, itemTwo), EvidenceCompleteness.builder().build());

        EngineEvaluationSummary summary = newEngine(now).evaluate(bundle, reg, EnvironmentScope.TEST);
        assertThat(summary.aggregateStatus()).isEqualTo(EvaluationStatus.VIOLATED);
        assertThat(summary.results().getFirst().reasonCode()).isEqualTo(EvaluationReasonCode.PREDICATE_VIOLATED);
    }

    @Test
    void counterEvidenceLossIsInconclusiveBeforeCountingChildren() {
        CounterReconciliationInvariant inv = CounterReconciliationInvariant.builder()
            .id("counter.loss")
            .version("1.0.0")
            .description("Stored item count equals complete child population")
            .metadata(TEST_META)
            .parentEntityType("order")
            .storedCounterAttribute("item_count")
            .populationKeyAttribute("order_id")
            .expectedChildCountAttribute("expected_items")
            .childEntityType("order_item")
            .aggregation(CounterReconciliationInvariant.Aggregation.COUNT)
            .build();
        DefaultInvariantRegistry reg = new DefaultInvariantRegistry();
        reg.register(inv);
        Instant now = Instant.parse("2026-12-09T10:00:00Z");
        EvidenceEvent parent = EvidenceEvent.builder()
            .eventId("loss-parent")
            .eventType(EventType.DOMAIN_STATE_CHANGE)
            .timing(TimestampInfo.of(now, ClockSource.SYSTEM))
            .service(ServiceIdentity.of("orders"))
            .execution(ExecutionContext.builder().entityType("order").entityId("order-43").build())
            .operation(new OperationInfo("order.finalize", OperationKind.INTERNAL, Outcome.SUCCESS))
            .attribute("item_count", AttributeValue.ofInteger(3L))
            .attribute("order_id", AttributeValue.ofString("order-43"))
            .attribute("expected_items", AttributeValue.ofInteger(2L))
            .provenance(EvidenceProvenance.direct(EvidenceOrigin.EXPLICIT_API, "test", "0.1"))
            .build();
        EvidenceBundle bundle = new EvidenceBundle(
            "1", "b-count-loss", now, List.of(parent),
            EvidenceCompleteness.builder().droppedEventCount(1).build());

        EngineEvaluationSummary summary = newEngine(now).evaluate(bundle, reg, EnvironmentScope.TEST);
        assertThat(summary.aggregateStatus()).isEqualTo(EvaluationStatus.INCONCLUSIVE);
        assertThat(summary.results().getFirst().reasonCode()).isEqualTo(EvaluationReasonCode.EVIDENCE_LOSS);
    }

    @Test
    void uniquenessDistinguishesRepeatedSameOwnerFromDistinctActiveOwners() {
        UniquenessInvariant inv = UniquenessInvariant.builder()
            .id("resource.unique_owner")
            .version("1.0.0")
            .description("At most one active owner per resource")
            .metadata(TEST_META)
            .entityType("assignment")
            .uniquenessKeyAttribute("resource_key")
            .ownerAttribute("owner_key")
            .activeStates(Set.of("ACTIVE"))
            .build();

        DefaultInvariantRegistry reg = new DefaultInvariantRegistry();
        reg.register(inv);

        Instant now = Instant.parse("2026-12-09T10:00:00Z");
        EvidenceEvent boundary = EvidenceEvent.builder()
            .eventId("bnd-1")
            .eventType(EventType.INVARIANT_BOUNDARY)
            .timing(TimestampInfo.of(now, ClockSource.SYSTEM))
            .service(ServiceIdentity.of("svc"))
            .execution(ExecutionContext.builder().entityType("assignment").build())
            .operation(new OperationInfo("snapshot", OperationKind.INTERNAL, Outcome.SUCCESS))
            .provenance(EvidenceProvenance.direct(EvidenceOrigin.INVARIANT_HOOK, "test", "0.1"))
            .build();

        EvidenceEvent a1 = stateEvent("a1", "assignment", "as-1", "PENDING", "ACTIVE", null, now)
            .attribute("resource_key", AttributeValue.ofString("res-1"))
            .attribute("owner_key", AttributeValue.ofString("owner-A"))
            .build();
        EvidenceEvent a2SameOwner = stateEvent("a2", "assignment", "as-1", "ACTIVE", "ACTIVE", null, now)
            .attribute("resource_key", AttributeValue.ofString("res-1"))
            .attribute("owner_key", AttributeValue.ofString("owner-A"))
            .build();

        EvidenceBundle sameOwnerBundle = new EvidenceBundle(
            "1", "b-uniq-ok", now, List.of(boundary, a1, a2SameOwner), EvidenceCompleteness.builder().build()
        );
        assertThat(newEngine(now).evaluate(sameOwnerBundle, reg, EnvironmentScope.TEST).aggregateStatus())
            .isEqualTo(EvaluationStatus.SATISFIED);

        EvidenceEvent a3OtherOwner = stateEvent("a3", "assignment", "as-2", "PENDING", "ACTIVE", null, now)
            .attribute("resource_key", AttributeValue.ofString("res-1"))
            .attribute("owner_key", AttributeValue.ofString("owner-B"))
            .build();
        EvidenceBundle conflictBundle = new EvidenceBundle(
            "1", "b-uniq-bad", now, List.of(boundary, a1, a3OtherOwner), EvidenceCompleteness.builder().build()
        );
        assertThat(newEngine(now).evaluate(conflictBundle, reg, EnvironmentScope.TEST).aggregateStatus())
            .isEqualTo(EvaluationStatus.VIOLATED);
    }

    @Test
    void eventStateConsistencyEnforcesCorrelationContractAndGraceWindow() {
        InvariantMetadata ecMeta = new InvariantMetadata(
            "qa",
            Severity.ERROR,
            Set.of(EnvironmentScope.TEST),
            ConsistencyModel.EVENTUALLY_CONSISTENT,
            Optional.of(new GraceWindowPolicy(Duration.ofSeconds(10), GraceWindowBasis.OBSERVED_TIME))
        );

        EventStateConsistencyInvariant inv = EventStateConsistencyInvariant.builder()
            .id("event.state.consistency")
            .version("1.0.0")
            .description("Published event matches entity state")
            .metadata(ecMeta)
            .emittedEventType(EventType.MESSAGE_PUBLISH)
            .expectedEventOutcome(Outcome.SUCCESS)
            .entityType("order_record")
            .expectedState("CONFIRMED")
            .build();

        DefaultInvariantRegistry reg = new DefaultInvariantRegistry();
        reg.register(inv);

        Instant emittedAt = Instant.parse("2026-12-09T10:00:00Z");
        String traceId = "0123456789abcdef0123456789abcdef";

        EvidenceEvent published = EvidenceEvent.builder()
            .eventId("pub-1")
            .eventType(EventType.MESSAGE_PUBLISH)
            .timing(TimestampInfo.of(emittedAt, ClockSource.SYSTEM))
            .service(ServiceIdentity.of("svc"))
            .execution(ExecutionContext.builder()
                .traceId(traceId)
                .correlationId("corr-1")
                .entityType("order_record")
                .entityId("ord-1")
                .build())
            .operation(new OperationInfo("publishConfirmed", OperationKind.PRODUCER, Outcome.SUCCESS))
            .provenance(EvidenceProvenance.direct(EvidenceOrigin.EXPLICIT_API, "test", "0.1"))
            .build();

        // Unrelated entity sharing ONLY traceId must NOT satisfy published event
        EvidenceEvent unrelatedSameTrace = stateEvent("st-other", "order_record", "ord-OTHER", "NEW", "CONFIRMED", null, emittedAt)
            .execution(ExecutionContext.builder().traceId(traceId).entityType("order_record").entityId("ord-OTHER").build())
            .build();

        EvidenceBundle withinWindow = new EvidenceBundle(
            "1", "b-ec-1", emittedAt, List.of(published, unrelatedSameTrace), EvidenceCompleteness.builder().build()
        );
        // Evaluation 2s after emission -> WITHIN_GRACE_WINDOW
        EngineEvaluationSummary withinRes = newEngine(emittedAt.plusSeconds(2)).evaluate(withinWindow, reg, EnvironmentScope.TEST);
        assertThat(withinRes.results().get(0).status()).isEqualTo(EvaluationStatus.NOT_EVALUATED);
        assertThat(withinRes.results().get(0).reasonCode()).isEqualTo(EvaluationReasonCode.WITHIN_GRACE_WINDOW);

        // Evaluation 15s after emission (past grace window), only traceId shared -> VIOLATED
        EngineEvaluationSummary pastRes = newEngine(emittedAt.plusSeconds(15)).evaluate(withinWindow, reg, EnvironmentScope.TEST);
        assertThat(pastRes.results().get(0).status()).isEqualTo(EvaluationStatus.VIOLATED);

        // Now add matching correlationId + (entityType, entityId) -> SATISFIED
        EvidenceEvent matchingState = stateEvent("st-match", "order_record", "ord-1", "NEW", "CONFIRMED", null, emittedAt)
            .execution(ExecutionContext.builder()
                .traceId(traceId)
                .correlationId("corr-1")
                .entityType("order_record")
                .entityId("ord-1")
                .build())
            .build();
        EvidenceBundle matchedBundle = new EvidenceBundle(
            "1", "b-ec-2", emittedAt, List.of(published, matchingState), EvidenceCompleteness.builder().build()
        );
        EngineEvaluationSummary okRes = newEngine(emittedAt.plusSeconds(15)).evaluate(matchedBundle, reg, EnvironmentScope.TEST);
        assertThat(okRes.results().get(0).status()).isEqualTo(EvaluationStatus.SATISFIED);

        // A matching event that arrives within the configured grace window does not produce
        // a premature finding; the invariant remains explicitly deferred until the window ends.
        EngineEvaluationSummary matchedWithinWindow = newEngine(emittedAt.plusSeconds(2))
            .evaluate(matchedBundle, reg, EnvironmentScope.TEST);
        assertThat(matchedWithinWindow.results().get(0).status())
            .isEqualTo(EvaluationStatus.NOT_EVALUATED);
        assertThat(matchedWithinWindow.results().get(0).reasonCode())
            .isEqualTo(EvaluationReasonCode.WITHIN_GRACE_WINDOW);
    }

    private static EvidenceEvent txEvent(String id, EventType type, String txId, Outcome outcome, Instant ts) {
        return EvidenceEvent.builder()
            .eventId(id)
            .eventType(type)
            .timing(TimestampInfo.of(ts, ClockSource.SYSTEM))
            .service(ServiceIdentity.of("svc"))
            .execution(ExecutionContext.builder().transactionId(txId).build())
            .operation(new OperationInfo("tx", OperationKind.INTERNAL, outcome))
            .provenance(EvidenceProvenance.direct(EvidenceOrigin.STARTER_HOOK, "tx", "0.1"))
            .build();
    }

    private static EvidenceEvent.Builder stateEvent(
        String id, String entityType, String entityId, String from, String to, String txId, Instant ts
    ) {
        return EvidenceEvent.builder()
            .eventId(id)
            .eventType(EventType.DOMAIN_STATE_CHANGE)
            .timing(TimestampInfo.of(ts, ClockSource.SYSTEM))
            .service(ServiceIdentity.of("svc"))
            .execution(ExecutionContext.builder()
                .entityType(entityType)
                .entityId(entityId)
                .transactionId(txId)
                .build())
            .operation(new OperationInfo("mutate", OperationKind.INTERNAL, Outcome.SUCCESS))
            .attribute("previousState", AttributeValue.ofEnum(from))
            .attribute("newState", AttributeValue.ofEnum(to))
            .provenance(EvidenceProvenance.direct(EvidenceOrigin.EXPLICIT_API, "test", "0.1"));
    }
}
