package io.devscope.storage.query;

import io.devscope.api.evidence.ClockSource;
import io.devscope.api.evidence.EventType;
import io.devscope.api.evidence.EvidenceOrigin;
import io.devscope.api.evidence.OperationKind;
import io.devscope.api.evidence.Outcome;
import io.devscope.evidence.completeness.EvidenceCompleteness;
import io.devscope.evidence.model.EvidenceBundle;
import io.devscope.evidence.model.EvidenceEvent;
import io.devscope.evidence.model.EvidenceProvenance;
import io.devscope.evidence.model.EvidenceRelationship;
import io.devscope.evidence.model.ExecutionContext;
import io.devscope.evidence.model.OperationInfo;
import io.devscope.evidence.model.RelationshipTargetScope;
import io.devscope.evidence.model.ServiceIdentity;
import io.devscope.evidence.model.TimestampInfo;
import io.devscope.api.evidence.RelationshipType;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BoundedMultiBundleEvidenceAssemblerTest {
    private static final AssemblyLimits LIMITS = new AssemblyLimits(4, 10, 1_000);

    @Test
    void validatesRequestBeforeInvokingSource() {
        FakeSource source = new FakeSource(Map.of());
        BoundedMultiBundleEvidenceAssembler assembler = new BoundedMultiBundleEvidenceAssembler(source);

        assertThatThrownBy(() -> assembler.assemble(null)).isInstanceOf(AssemblyValidationException.class);
        assertThatThrownBy(() -> new MultiBundleEvidenceRequest(List.of(), LIMITS))
            .isInstanceOf(AssemblyValidationException.class);
        assertThatThrownBy(() -> new MultiBundleEvidenceRequest(List.of(" "), LIMITS))
            .isInstanceOf(AssemblyValidationException.class);
        assertThatThrownBy(() -> new MultiBundleEvidenceRequest(List.of("a", "a"), LIMITS))
            .isInstanceOf(AssemblyValidationException.class);
        assertThatThrownBy(() -> new MultiBundleEvidenceRequest(Arrays.asList((String) null), LIMITS))
            .isInstanceOf(AssemblyValidationException.class);
        assertThatThrownBy(() -> new MultiBundleEvidenceRequest(List.of("a"), null))
            .isInstanceOf(AssemblyValidationException.class);
        assertThatThrownBy(() -> new AssemblyLimits(0, 1, 1)).isInstanceOf(AssemblyValidationException.class);
        assertThatThrownBy(() -> new AssemblyLimits(1, -1, 1)).isInstanceOf(AssemblyValidationException.class);
        assertThatThrownBy(() -> new AssemblyLimits(1, 1, 0)).isInstanceOf(AssemblyValidationException.class);
        assertThatThrownBy(() -> new AssemblyLimits(AssemblyLimits.MAX_BUNDLES_HARD_CEILING + 1, 1, 1))
            .isInstanceOf(AssemblyValidationException.class);
        assertThat(source.calls).isEmpty();
    }

    @Test
    void preservesCallerAndRecordedOrderingAndCompleteness() {
        EvidenceBundle a = bundle("a", event("a-event", null));
        EvidenceBundle b = bundle("b", event("b-first", null), event("b-second", null));
        FakeSource source = new FakeSource(Map.of("a", replay(a, 10), "b", replay(b, 20)));

        MultiBundleEvidenceAssembly result = new BoundedMultiBundleEvidenceAssembler(source)
            .assemble(new MultiBundleEvidenceRequest(List.of("a", "b"), LIMITS));

        assertThat(result.requestedBundleIds()).containsExactly("a", "b");
        assertThat(result.bundleResults()).extracting(BundleAssemblyResult::bundleId).containsExactly("a", "b");
        assertThat(result.bundleResults().get(1).replay().bundle().orElseThrow().events())
            .extracting(EvidenceEvent::eventId).containsExactly("b-first", "b-second");
        assertThat(result.requestedSetStatus()).isEqualTo(AggregateRequestedSetStatus.REQUESTED_SET_REPLAYED);
        assertThat(result.aggregateCompleteness()).isEqualTo(AggregateEvidenceCompleteness.COMPLETE_FOR_REQUESTED_EVIDENCE);
        assertThat(result.workflowPopulationCompleteness()).isEqualTo(WorkflowPopulationCompleteness.UNKNOWN);
        assertThat(result.replayedEventCount()).isEqualTo(3);
        assertThat(source.calls).containsExactly("a", "b");
    }

    @Test
    void aggregatesBudgetsAcrossSequentialBundles() {
        EvidenceBundle a = bundle("a", event("a-event", null), event("a-two", null));
        EvidenceBundle b = bundle("b", event("b-event", null));
        FakeSource source = new FakeSource(Map.of("a", replay(a, 10), "b", replay(b, 10)));

        MultiBundleEvidenceAssembly result = new BoundedMultiBundleEvidenceAssembler(source)
            .assemble(new MultiBundleEvidenceRequest(List.of("a", "b"), new AssemblyLimits(2, 3, 20)));

        assertThat(result.requestedSetStatus()).isEqualTo(AggregateRequestedSetStatus.REQUESTED_SET_REPLAYED);
        assertThat(source.budgets.get("b").maxEvents()).isEqualTo(1);
        assertThat(source.budgets.get("b").maxDecodedPayloadBytes()).isEqualTo(10);
    }

    @Test
    void preservesEarlierSuccessAndStopsAfterLimit() {
        EvidenceBundle a = bundle("a", event("a-event", null));
        EvidenceBundle b = bundle("b", event("b-event", null), event("b-two", null));
        EvidenceBundle c = bundle("c", event("c-event", null));
        FakeSource source = new FakeSource(Map.of(
            "a", replay(a, 5),
            "b", BoundedBundleReplay.failed(BundleReplayStatus.LIMIT_EXCEEDED,
                new ReplayFailure(ReplayFailure.Kind.LIMIT_EXCEEDED, "too large"), 2, 0),
            "c", replay(c, 5)
        ));

        MultiBundleEvidenceAssembly result = new BoundedMultiBundleEvidenceAssembler(source)
            .assemble(new MultiBundleEvidenceRequest(List.of("a", "b", "c"), new AssemblyLimits(3, 3, 100)));

        assertThat(result.bundleResults()).hasSize(3);
        assertThat(result.bundleResults().get(0).replay().status()).isEqualTo(BundleReplayStatus.REPLAYED);
        assertThat(result.bundleResults().get(1).replay().status()).isEqualTo(BundleReplayStatus.LIMIT_EXCEEDED);
        assertThat(result.bundleResults().get(2).replay().status()).isEqualTo(BundleReplayStatus.NOT_ATTEMPTED);
        assertThat(result.requestedSetStatus()).isEqualTo(AggregateRequestedSetStatus.PARTIAL_REQUESTED_SET);
        assertThat(source.calls).containsExactly("a", "b");
    }

    @Test
    void preservesPartialAvailabilityAndDoesNotTurnFailureIntoNotFound() {
        EvidenceBundle a = bundle("a", event("a-event", null));
        FakeSource source = new FakeSource(Map.of(
            "a", replay(a, 1),
            "missing", BoundedBundleReplay.notFound(),
            "unavailable", BoundedBundleReplay.failed(BundleReplayStatus.UNAVAILABLE,
                new ReplayFailure(ReplayFailure.Kind.UNAVAILABLE, "segment unavailable"), 0, 0)
        ));

        MultiBundleEvidenceAssembly result = new BoundedMultiBundleEvidenceAssembler(source)
            .assemble(new MultiBundleEvidenceRequest(List.of("a", "missing", "unavailable"), LIMITS));

        assertThat(result.requestedSetStatus()).isEqualTo(AggregateRequestedSetStatus.PARTIAL_REQUESTED_SET);
        assertThat(result.aggregateCompleteness()).isEqualTo(AggregateEvidenceCompleteness.UNKNOWN);
        assertThat(result.bundleResults()).extracting(r -> r.replay().status())
            .containsExactly(BundleReplayStatus.REPLAYED, BundleReplayStatus.NOT_FOUND, BundleReplayStatus.UNAVAILABLE);
    }

    @Test
    void reportsStorageUnavailableWhenNoRequestedBundleCanBeRead() {
        FakeSource source = new FakeSource(Map.of(
            "a", BoundedBundleReplay.failed(BundleReplayStatus.UNAVAILABLE,
                new ReplayFailure(ReplayFailure.Kind.UNAVAILABLE, "closed"), 0, 0),
            "b", BoundedBundleReplay.failed(BundleReplayStatus.UNCLASSIFIED_FAILURE,
                new ReplayFailure(ReplayFailure.Kind.UNCLASSIFIED, "unknown"), 0, 0)
        ));
        MultiBundleEvidenceAssembly result = new BoundedMultiBundleEvidenceAssembler(source)
            .assemble(new MultiBundleEvidenceRequest(List.of("a", "b"), LIMITS));
        assertThat(result.requestedSetStatus()).isEqualTo(AggregateRequestedSetStatus.STORAGE_UNAVAILABLE);
        assertThat(result.aggregateCompleteness()).isEqualTo(AggregateEvidenceCompleteness.UNKNOWN);
    }

    @Test
    void preservesUnclassifiedFailureAndRejectsImpossibleCounters() {
        FakeSource source = new FakeSource(Map.of(
            "bad", BoundedBundleReplay.replayed(bundle("bad", event("e", null)), 2, 1)
        ));
        assertThatThrownBy(() -> new BoundedMultiBundleEvidenceAssembler(source).assemble(
            new MultiBundleEvidenceRequest(List.of("bad"), new AssemblyLimits(1, 1, 10))))
            .isInstanceOf(IllegalStateException.class);

        FakeSource throwing = new FakeSource(Map.of());
        throwing.failure = new IOException("storage down");
        MultiBundleEvidenceAssembly result = new BoundedMultiBundleEvidenceAssembler(throwing).assemble(
            new MultiBundleEvidenceRequest(List.of("a"), LIMITS));
        assertThat(result.bundleResults().get(0).replay().status()).isEqualTo(BundleReplayStatus.UNAVAILABLE);
    }

    @Test
    void detectsDuplicatesAndResolvesOnlyExplicitRelationships() {
        EvidenceEvent target = event("target", null);
        EvidenceEvent sourceEvent = event("source", "target");
        EvidenceEvent duplicate = event("target", null);
        EvidenceBundle a = bundle("a", sourceEvent, target);
        EvidenceBundle b = bundle("b", duplicate);
        FakeSource source = new FakeSource(Map.of("a", replay(a, 1), "b", replay(b, 1)));

        MultiBundleEvidenceAssembly result = new BoundedMultiBundleEvidenceAssembler(source).assemble(
            new MultiBundleEvidenceRequest(List.of("a", "b"), new AssemblyLimits(2, 10, 100)));

        assertThat(result.duplicateEventIds()).singleElement()
            .satisfies(d -> {
                assertThat(d.eventId()).isEqualTo("target");
                assertThat(d.bundleIds()).containsExactly("a", "b");
                assertThat(d.occurrenceCount()).isEqualTo(2);
            });
        assertThat(result.relationshipResolutions()).singleElement()
            .satisfies(r -> assertThat(r.status()).isEqualTo(RelationshipResolutionStatus.UNKNOWN_SCOPE));
    }

    @Test
    void resolvesUniqueAndMissingTargetsWithoutInferringSharedIdentifiers() {
        EvidenceEvent unique = event("unique", null);
        EvidenceEvent sourceEvent = eventWithRelationships("source", List.of(
            EvidenceRelationship.of("unique", RelationshipType.CORRELATED_WITH),
            EvidenceRelationship.of("absent", RelationshipType.CAUSED_BY)
        ));
        EvidenceBundle bundle = bundle("a", sourceEvent, unique);
        FakeSource source = new FakeSource(Map.of("a", replay(bundle, 1)));

        MultiBundleEvidenceAssembly result = new BoundedMultiBundleEvidenceAssembler(source).assemble(
            new MultiBundleEvidenceRequest(List.of("a"), LIMITS));

        assertThat(result.relationshipResolutions()).extracting(RelationshipResolution::status)
            .containsExactly(RelationshipResolutionStatus.UNKNOWN_SCOPE,
                RelationshipResolutionStatus.UNKNOWN_SCOPE);
    }

    @Test
    void explicitTargetScopeStillAbstainsUntilResolverIsImplemented() {
        EvidenceEvent sourceEvent = eventWithRelationships("source", List.of(
            new EvidenceRelationship("target", RelationshipType.CAUSED_BY,
                Optional.empty(), Optional.empty(), RelationshipTargetScope.EXPLICIT_BUNDLE,
                Optional.of("target-bundle"))));
        EvidenceBundle sourceBundle = bundle("source-bundle", sourceEvent);
        FakeSource source = new FakeSource(Map.of("source-bundle", replay(sourceBundle, 1)));

        MultiBundleEvidenceAssembly result = new BoundedMultiBundleEvidenceAssembler(source).assemble(
            new MultiBundleEvidenceRequest(List.of("source-bundle"), LIMITS));

        assertThat(result.relationshipResolutions()).singleElement()
            .satisfies(relationship -> assertThat(relationship.status())
                .isEqualTo(RelationshipResolutionStatus.UNKNOWN_SCOPE));
    }

    @Test
    void unknownBundleCompletenessRemainsUnknown() {
        EvidenceCompleteness incompleteKnowledge = new EvidenceCompleteness(
            Set.of(), Set.of(), Set.of(), 0, 0, false, 0, 0, 0, true, false, true, true
        );
        EvidenceBundle bundle = new EvidenceBundle("1", "a", Instant.now(), List.of(event("e", null)), incompleteKnowledge);
        FakeSource source = new FakeSource(Map.of("a", replay(bundle, 1)));
        MultiBundleEvidenceAssembly result = new BoundedMultiBundleEvidenceAssembler(source).assemble(
            new MultiBundleEvidenceRequest(List.of("a"), LIMITS));
        assertThat(result.aggregateCompleteness()).isEqualTo(AggregateEvidenceCompleteness.UNKNOWN);
        assertThat(result.workflowPopulationCompleteness()).isEqualTo(WorkflowPopulationCompleteness.UNKNOWN);
    }

    private static BoundedBundleReplay replay(EvidenceBundle bundle, long bytes) {
        return BoundedBundleReplay.replayed(bundle, bundle.events().size(), bytes);
    }

    private static EvidenceBundle bundle(String id, EvidenceEvent... events) {
        return new EvidenceBundle("1", id, Instant.parse("2026-12-11T00:00:00Z"), List.of(events),
            EvidenceCompleteness.builder().build());
    }

    private static EvidenceEvent event(String id, String target) {
        return eventWithRelationships(id, target == null ? List.of() : List.of(
            EvidenceRelationship.of(target, RelationshipType.CORRELATED_WITH)));
    }

    private static EvidenceEvent eventWithRelationships(String id, List<EvidenceRelationship> relationships) {
        return EvidenceEvent.builder().eventId(id).eventType(EventType.DOMAIN_STATE_CHANGE)
            .timing(TimestampInfo.of(Instant.parse("2026-12-11T00:00:00Z"), ClockSource.SYSTEM))
            .service(ServiceIdentity.of("svc"))
            .execution(ExecutionContext.builder().traceId("0123456789abcdef0123456789abcdef").build())
            .operation(new OperationInfo("operation", OperationKind.INTERNAL, Outcome.SUCCESS))
            .relationships(relationships)
            .provenance(EvidenceProvenance.direct(EvidenceOrigin.EXPLICIT_API, "test", "1"))
            .build();
    }

    private static final class FakeSource implements BoundedBundleReplaySource {
        private final Map<String, BoundedBundleReplay> responses;
        private final List<String> calls = new ArrayList<>();
        private final Map<String, ReplayBudget> budgets = new java.util.LinkedHashMap<>();
        private IOException failure;

        private FakeSource(Map<String, BoundedBundleReplay> responses) {
            this.responses = responses;
        }

        @Override
        public BoundedBundleReplay replayBundle(String bundleId, ReplayBudget budget) throws IOException {
            calls.add(bundleId);
            budgets.put(bundleId, budget);
            if (failure != null) throw failure;
            return responses.getOrDefault(bundleId, BoundedBundleReplay.notFound());
        }
    }
}
