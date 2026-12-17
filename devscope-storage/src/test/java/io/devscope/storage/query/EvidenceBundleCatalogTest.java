package io.devscope.storage.query;

import io.devscope.api.evidence.ClockSource;
import io.devscope.api.evidence.EventType;
import io.devscope.api.evidence.EvidenceOrigin;
import io.devscope.api.evidence.OperationKind;
import io.devscope.api.evidence.Outcome;
import io.devscope.core.time.FixedEvidenceClock;
import io.devscope.evidence.completeness.EvidenceCompleteness;
import io.devscope.evidence.model.EvidenceBundle;
import io.devscope.evidence.model.EvidenceEvent;
import io.devscope.evidence.model.EvidenceProvenance;
import io.devscope.evidence.model.ExecutionContext;
import io.devscope.evidence.model.OperationInfo;
import io.devscope.evidence.model.ServiceIdentity;
import io.devscope.evidence.model.TimestampInfo;
import io.devscope.storage.bundle.LocalEvidenceStore;
import io.devscope.storage.config.StorageConfig;
import io.devscope.storage.config.SyncMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EvidenceBundleCatalogTest {
    @TempDir
    Path tempDir;

    @Test
    void listsExactMetadataInDeterministicPagesAndReplaysIds() throws Exception {
        Instant now = Instant.parse("2026-12-10T10:00:00Z");
        try (LocalEvidenceStore store = LocalEvidenceStore.open(
            StorageConfig.builder(tempDir).syncMode(SyncMode.FSYNC_PER_BATCH).build(),
            new FixedEvidenceClock(now))) {
            for (int i = 0; i < 3; i++) {
                assertThat(store.submitBundle(bundle("b-" + i, "e-" + i, now.plusSeconds(i))))
                    .isEqualTo(LocalEvidenceStore.EnqueueResult.ACCEPTED_IN_QUEUE);
            }
            store.flushAndSync();

            EvidenceBundleCatalog catalog = store.bundleCatalog();
            BundleCatalogPage first = catalog.list(BundleCatalogRequest.firstPage(2));
            assertThat(first.completeness()).isEqualTo(CatalogCompleteness.COMPLETE);
            assertThat(first.bundles()).extracting(BundleSummary::bundleId)
                .containsExactly("b-0", "b-1");
            assertThat(first.bundles().get(0).schemaVersion()).isEqualTo("1");
            assertThat(first.bundles().get(0).eventCount()).hasValue(1);
            assertThat(first.bundles().get(0).availability()).isEqualTo(BundleAvailability.PERSISTED);
            assertThat(first.nextCursor()).isPresent();
            assertThat(store.replayBundle(first.bundles().get(0).bundleId())).isPresent();

            BundleCatalogPage second = catalog.list(new BundleCatalogRequest(2, first.nextCursor()));
            assertThat(second.bundles()).extracting(BundleSummary::bundleId).containsExactly("b-2");
            assertThat(second.nextCursor()).isEmpty();
        }
    }

    @Test
    void paginatesSubMillisecondBundleTimestampsWithoutDuplicatesOrSkips() throws Exception {
        Instant base = Instant.parse("2026-12-10T10:00:00Z");
        List<String> expected = List.of("nano-0", "nano-1", "nano-2", "nano-3");
        try (LocalEvidenceStore store = LocalEvidenceStore.open(
            StorageConfig.builder(tempDir).syncMode(SyncMode.FSYNC_PER_BATCH).build(),
            new FixedEvidenceClock(base))) {
            for (int i = 0; i < expected.size(); i++) {
                store.submitBundle(bundle(expected.get(i), "event-" + i, base.plusNanos(i + 1)));
            }
            store.flushAndSync();

            EvidenceBundleCatalog catalog = store.bundleCatalog();
            java.util.ArrayList<String> actual = new java.util.ArrayList<>();
            java.util.Optional<String> cursor = java.util.Optional.empty();
            do {
                BundleCatalogPage page = catalog.list(new BundleCatalogRequest(1, cursor));
                actual.addAll(page.bundles().stream().map(BundleSummary::bundleId).toList());
                cursor = page.nextCursor();
            } while (cursor.isPresent());

            assertThat(actual).containsExactlyElementsOf(expected);
            assertThat(actual).doesNotHaveDuplicates();
        }
    }

    @Test
    void rejectsCursorAfterConcurrentIndexPublication() throws Exception {
        Instant now = Instant.parse("2026-12-10T10:00:00Z");
        try (LocalEvidenceStore store = LocalEvidenceStore.open(
            StorageConfig.builder(tempDir).syncMode(SyncMode.FSYNC_PER_BATCH).build(),
            new FixedEvidenceClock(now))) {
            store.submitBundle(bundle("b-0", "e-0", now));
            store.submitBundle(bundle("b-existing", "e-existing", now.plusMillis(1)));
            store.flushAndSync();
            BundleCatalogPage page = store.bundleCatalog().list(BundleCatalogRequest.firstPage(1));
            store.submitBundle(bundle("b-1", "e-1", now.plusSeconds(1)));
            store.flushAndSync();

            assertThatThrownBy(() -> store.bundleCatalog().list(new BundleCatalogRequest(1, page.nextCursor())))
                .isInstanceOf(java.io.IOException.class)
                .hasMessageContaining("Stale bundle catalog cursor");
        }
    }

    @Test
    void deferredDurabilityIsNotReportedBeforeRotationAndIsRecoveredAfterCleanClose() throws Exception {
        Instant now = Instant.parse("2026-12-10T10:00:00Z");
        StorageConfig config = StorageConfig.builder(tempDir)
            .syncMode(SyncMode.FSYNC_ON_ROTATION_AND_SHUTDOWN).build();
        LocalEvidenceStore store = LocalEvidenceStore.open(config, new FixedEvidenceClock(now));
        store.submitBundle(bundle("deferred", "event", now));
        store.flushAndSync();
        assertThat(store.bundleCatalog().list(BundleCatalogRequest.firstPage(10)).bundles()).isEmpty();
        store.close();

        try (LocalEvidenceStore reopened = LocalEvidenceStore.open(config, new FixedEvidenceClock(now))) {
            BundleCatalogPage page = reopened.bundleCatalog().list(BundleCatalogRequest.firstPage(10));
            assertThat(page.bundles()).hasSize(1);
            assertThat(page.bundles().get(0).availability()).isEqualTo(BundleAvailability.PERSISTED);
        }
    }

    @Test
    void validatesCursorAndReportsClosedStorageExplicitly() throws Exception {
        Instant now = Instant.parse("2026-12-10T10:00:00Z");
        LocalEvidenceStore store = LocalEvidenceStore.open(
            StorageConfig.builder(tempDir).syncMode(SyncMode.FSYNC_PER_BATCH).build(),
            new FixedEvidenceClock(now));
        store.submitBundle(bundle("b-0", "e-0", now));
        store.flushAndSync();
        assertThatThrownBy(() -> store.bundleCatalog().list(
            new BundleCatalogRequest(10, java.util.Optional.of("not-a-cursor"))))
            .isInstanceOf(IllegalArgumentException.class);
        store.close();
        assertThatThrownBy(() -> store.bundleCatalog().list(BundleCatalogRequest.firstPage(10)))
            .isInstanceOf(java.io.IOException.class)
            .hasMessageContaining("closed");
    }

    private static EvidenceBundle bundle(String bundleId, String eventId, Instant observedAt) {
        EvidenceEvent event = EvidenceEvent.builder()
            .eventId(eventId)
            .eventType(EventType.DOMAIN_STATE_CHANGE)
            .timing(TimestampInfo.of(observedAt, ClockSource.SYSTEM))
            .service(ServiceIdentity.of("catalog-test"))
            .execution(ExecutionContext.builder().entityType("order").entityId(bundleId).build())
            .operation(new OperationInfo("workflow.advance", OperationKind.INTERNAL, Outcome.SUCCESS))
            .provenance(EvidenceProvenance.direct(EvidenceOrigin.EXPLICIT_API, "test", "1"))
            .build();
        return new EvidenceBundle("1", bundleId, observedAt, List.of(event), EvidenceCompleteness.builder().build());
    }
}
