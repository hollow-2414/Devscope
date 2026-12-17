package io.devscope.spring.boot.autoconfigure.capture;

import io.devscope.api.capture.BundleAdmissionReceipt;
import io.devscope.api.capture.BundleLifecycleEvent;
import io.devscope.api.evidence.CompletenessStatus;
import io.devscope.api.evidence.EventType;
import io.devscope.api.evidence.EvidenceOrigin;
import io.devscope.api.evidence.OperationKind;
import io.devscope.api.evidence.Outcome;
import io.devscope.core.id.IdGenerator;
import io.devscope.core.id.UuidIdGenerator;
import io.devscope.core.privacy.AttributeAllowlist;
import io.devscope.core.privacy.DefaultRedactionPolicy;
import io.devscope.core.privacy.HmacIdentifierTokenizer;
import io.devscope.core.time.SystemEvidenceClock;
import io.devscope.evidence.model.AttributeValue;
import io.devscope.evidence.model.EvidenceBundle;
import io.devscope.evidence.model.EvidenceEvent;
import io.devscope.evidence.model.EvidenceProvenance;
import io.devscope.evidence.model.ExecutionContext;
import io.devscope.evidence.model.OperationInfo;
import io.devscope.spring.boot.autoconfigure.config.DevScopeProperties;
import io.devscope.storage.bundle.LocalEvidenceStore;
import io.devscope.storage.config.StorageConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class CanonicalEvidenceAdmissionTest {
    private static final EvidenceProvenance FIXTURE = EvidenceProvenance.direct(
        EvidenceOrigin.INVARIANT_HOOK, "in-memory-fixture", "1");
    private final SystemEvidenceClock clock = new SystemEvidenceClock();
    private final UuidIdGenerator ids = new UuidIdGenerator();

    // Independent source: no Spring context, client builders, collector or store.
    private static CompletionStage<BundleAdmissionReceipt> observe(CanonicalEvidenceAdmission admission,
            String name, Set<String> missing) {
        return admission.submitWithReceipt(FIXTURE, new CanonicalEvidenceAdmission.Observation(
            EventType.SERVICE_OPERATION, new OperationInfo(name, OperationKind.INTERNAL, Outcome.SUCCESS),
            ExecutionContext.builder().entityType("order").entityId("private-id").build(),
            Map.of("password", AttributeValue.ofString("private-value")), List.of(), missing));
    }

    @Test
    void nativeAndIndependentObservationsPreservePrivacyIdentityAndAmbiguityAfterReplay(@TempDir Path dir)
            throws Exception {
        StorageConfig config = StorageConfig.builder(dir).build();
        EvidenceBundle nativeBundle;
        EvidenceBundle fixtureBundle;
        try (LocalEvidenceStore store = LocalEvidenceStore.open(config, clock)) {
            var collector = collector(store, ids);
            var client = client(collector);
            collector.start();
            try {
                String nativeId = await(client.operation("order.check").entityType("order").entityId("private-id")
                    .attribute("password", "private-value").recordWithReceipt()).bundleId().orElseThrow();
                String fixtureId = await(observe(client.admission(), "order.check", Set.of("source.eventEquivalence")))
                    .bundleId().orElseThrow();
                collector.stop();
                store.flushAndSync();
                nativeBundle = store.replayBundle(nativeId).orElseThrow();
                fixtureBundle = store.replayBundle(fixtureId).orElseThrow();
                EvidenceEvent first = nativeBundle.events().getFirst();
                EvidenceEvent second = fixtureBundle.events().getFirst();
                assertThat(first.provenance().instrumentationName()).isEqualTo("devscope-spring-boot");
                assertThat(second.provenance()).isEqualTo(FIXTURE);
                assertThat(second.eventId()).isNotEqualTo(first.eventId());
                assertThat(second.operation()).isEqualTo(first.operation());
                assertThat(second.execution()).isEqualTo(first.execution());
                for (var event : List.of(first, second)) {
                    assertThat(event.execution().entityId().orElseThrow()).startsWith("hmac:");
                    assertThat(event.attributes()).doesNotContainKey("password");
                    assertThat(event.missingFields()).contains("attribute:password");
                    assertThat(event.eventCompleteness()).isEqualTo(CompletenessStatus.PARTIAL);
                }
                assertThat(second.missingFields()).contains("source.eventEquivalence");
                assertThat(second.relationships()).isEmpty();
            } finally {
                collector.stop();
            }
        }
        try (var store = LocalEvidenceStore.open(config, clock)) {
            assertThat(store.replayBundle(nativeBundle.bundleId())).contains(nativeBundle);
            assertThat(store.replayBundle(fixtureBundle.bundleId())).contains(fixtureBundle);
        }
    }

    @Test
    void invalidObservationsFromBothSourcesFailAndLossIsVisibleOnNextBundle(@TempDir Path dir)
            throws Exception {
        try (var store = LocalEvidenceStore.open(StorageConfig.builder(dir).build(), clock)) {
            var collector = collector(store, ids);
            var client = client(collector);
            collector.start();
            try {
                String invalid = "a".repeat(2048);
                assertThat(await(observe(client.admission(), invalid, Set.of()))).isEqualTo(BundleAdmissionReceipt.failed());
                assertThat(await(client.operation(invalid).recordWithReceipt())).isEqualTo(BundleAdmissionReceipt.failed());
                String bundle = await(observe(client.admission(), "valid", Set.of())).bundleId().orElseThrow();
                collector.stop();
                store.flushAndSync();
                var loss = store.replayBundle(bundle).orElseThrow().completeness();
                assertThat(loss.droppedEventCount()).isEqualTo(2);
                assertThat(loss.missingSources()).contains("collector-drop");
                assertThat(collector.metricsSnapshot().collectorInvalidOrFailed()).isEqualTo(2);
            } finally {
                collector.stop();
            }
        }
    }

    @Test
    void fullQueueRejectsIndependentSourceWhileNativeWorkIsPending(@TempDir Path dir) throws Exception {
        CountDownLatch creatingBundle = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try (var store = LocalEvidenceStore.open(StorageConfig.builder(dir).build(), clock)) {
            var collector = collector(store, () -> {
                creatingBundle.countDown();
                try {
                    if (!release.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("batcher timed out");
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(ex);
                }
                return ids.newEventId();
            });
            var client = client(collector);
            collector.start();
            try {
                var first = client.operation("first").recordWithReceipt();
                assertThat(creatingBundle.await(5, TimeUnit.SECONDS)).isTrue();
                var queued = client.operation("queued").recordWithReceipt();
                var rejected = observe(client.admission(), "overflow", Set.of()).toCompletableFuture();
                assertThat(rejected).isCompletedWithValue(BundleAdmissionReceipt.rejected());
                release.countDown();
                assertThat(await(first).bundleId()).isPresent();
                String bundle = await(queued).bundleId().orElseThrow();
                collector.stop();
                store.flushAndSync();
                var loss = store.replayBundle(bundle).orElseThrow().completeness();
                assertThat(loss.droppedEventCount()).isOne();
                assertThat(loss.queueOverflowCount()).isOne();
                assertThat(loss.missingSources()).contains("collector-queue-overflow");
            } finally {
                release.countDown();
                collector.stop();
            }
        }
    }

    @Test
    void synchronousWorkflowScopePersistsAllAcceptedObservationsAsOneBundle(@TempDir Path dir) throws Exception {
        try (var store = LocalEvidenceStore.open(StorageConfig.builder(dir).build(), clock)) {
            var collector = collector(store, ids);
            var client = client(collector);
            var persisted = new java.util.concurrent.CompletableFuture<String>();
            client.addBundleLifecycleListener(event -> {
                if (event.phase() == BundleLifecycleEvent.Phase.PERSISTED) {
                    persisted.complete(event.bundleId());
                }
            });
            collector.start();
            try {
                var workflow = client.beginWorkflow("order.finalize");
                workflow.stateChange().entityType("order").entityId("order-42")
                    .operation("order.finalize").attribute("item_count", 3L)
                    .attribute("order_id", "order-42").attribute("expected_items", 2L).record();
                workflow.stateChange().entityType("order_item").entityId("item-1")
                    .operation("order.item.observe").attribute("order_id", "order-42").record();
                workflow.stateChange().entityType("order_item").entityId("item-2")
                    .operation("order.item.observe").attribute("order_id", "order-42").record();
                workflow.complete();
                assertThat(workflow.isComplete()).isTrue();
                String bundleId = persisted.get(5, TimeUnit.SECONDS);
                collector.stop();
                store.flushAndSync();
                assertThat(store.replayBundle(bundleId)).hasValueSatisfying(bundle ->
                    assertThat(bundle.events()).hasSize(3));
            } finally {
                collector.stop();
            }
        }
    }

    private AsyncBatchingEvidenceCollector collector(LocalEvidenceStore store, IdGenerator bundleIds) {
        return new AsyncBatchingEvidenceCollector(1, 1, Duration.ofMillis(10), Duration.ofSeconds(2),
            store, clock, bundleIds, new CollectorHealthMetrics());
    }

    private DefaultDevScopeClient client(AsyncBatchingEvidenceCollector collector) {
        var properties = new DevScopeProperties();
        properties.getPrivacy().setTokenizeEntityId(true);
        return new DefaultDevScopeClient(properties, collector,
            new DefaultRedactionPolicy(new AttributeAllowlist(Set.of()), Set.of(), null, 128),
            new HmacIdentifierTokenizer(new byte[32]), clock, ids, "test-instance");
    }

    private static BundleAdmissionReceipt await(CompletionStage<BundleAdmissionReceipt> stage) throws Exception {
        return stage.toCompletableFuture().get(5, TimeUnit.SECONDS);
    }
}
