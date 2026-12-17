package io.devscope.storage.bundle;

import io.devscope.api.evidence.ClockSource;
import io.devscope.api.evidence.EventType;
import io.devscope.api.evidence.EvidenceOrigin;
import io.devscope.api.evidence.OperationKind;
import io.devscope.api.evidence.Outcome;
import io.devscope.core.privacy.AttributeAllowlist;
import io.devscope.core.privacy.DefaultRedactionPolicy;
import io.devscope.evidence.codec.CanonicalJsonEvidenceCodec;
import io.devscope.evidence.completeness.EvidenceCompleteness;
import io.devscope.evidence.model.AttributeValue;
import io.devscope.evidence.model.EvidenceBundle;
import io.devscope.evidence.model.EvidenceEvent;
import io.devscope.evidence.model.EvidenceProvenance;
import io.devscope.evidence.model.OperationInfo;
import io.devscope.evidence.model.ServiceIdentity;
import io.devscope.evidence.model.TimestampInfo;
import io.devscope.storage.config.PlatformStoragePathProvider;
import io.devscope.storage.config.StorageConfig;
import io.devscope.storage.index.LocalMetadataIndex;
import io.devscope.storage.retention.RetentionEnforcer;
import io.devscope.storage.retention.SegmentPinRegistry;
import io.devscope.storage.retention.StorageHealthMetrics;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RetentionAndExportTest {

    @TempDir
    Path tempDir;

    @Test
    void retentionSkipsPinnedSegmentsAndDeletesOldestUnpinned() throws IOException {
        PlatformStoragePathProvider paths = new PlatformStoragePathProvider(tempDir);
        paths.ensureDirectories();

        Path seg1 = paths.segmentsDir().resolve("000001.dse");
        Path seg2 = paths.segmentsDir().resolve("000002.dse");
        Files.write(seg1, new byte[128]);
        Files.write(seg2, new byte[128]);

        StorageConfig cfg = StorageConfig.builder(tempDir)
            .maxTotalBytes(150L)
            .maxAge(Duration.ofHours(1))
            .build();
        SegmentPinRegistry pins = new SegmentPinRegistry();
        StorageHealthMetrics metrics = new StorageHealthMetrics();
        RetentionEnforcer enforcer = new RetentionEnforcer(cfg, pins, new LocalMetadataIndex(), metrics);

        Instant now = Instant.parse("2026-12-09T12:00:00Z");
        List<RetentionEnforcer.ClosedSegmentInfo> closed = List.of(
            new RetentionEnforcer.ClosedSegmentInfo(1L, seg1, now.minus(Duration.ofMinutes(30))),
            new RetentionEnforcer.ClosedSegmentInfo(2L, seg2, now.minus(Duration.ofMinutes(10)))
        );

        // Pin segment 1 -> retention must skip seg1 and delete seg2 to satisfy maxTotalBytes
        try (SegmentPinRegistry.PinLease lease = pins.pinSegments(Set.of(1L))) {
            int deleted = enforcer.enforce(closed, now);
            assertThat(deleted).isEqualTo(1);
            assertThat(Files.exists(seg1)).isTrue();
            assertThat(Files.exists(seg2)).isFalse();
        }
        assertThat(pins.isPinned(1L)).isFalse();
    }

    @Test
    void exportReRedactsAttributesPreservesMissingMarkersAndRejectsPathTraversal() throws IOException {
        PlatformStoragePathProvider paths = new PlatformStoragePathProvider(tempDir);
        paths.ensureDirectories();
        BundleExportImportService service = new BundleExportImportService(paths, new CanonicalJsonEvidenceCodec());

        Instant now = Instant.parse("2026-12-09T10:00:00Z");
        EvidenceEvent event = EvidenceEvent.builder()
            .eventId("evt-exp-1")
            .eventType(EventType.HTTP_SERVER)
            .timing(TimestampInfo.of(now, ClockSource.SYSTEM))
            .service(ServiceIdentity.of("svc"))
            .operation(new OperationInfo("GET /items", OperationKind.SERVER, Outcome.SUCCESS))
            .attribute("http.method", AttributeValue.ofEnum("GET"))
            .attribute("internal.debug", AttributeValue.ofString("sensitive-internal"))
            .provenance(EvidenceProvenance.direct(EvidenceOrigin.EXPLICIT_API, "test", "0.1"))
            .missingField("prior.redacted")
            .build();

        EvidenceBundle bundle = new EvidenceBundle(
            "1", "b-exp-1", now, List.of(event),
            EvidenceCompleteness.builder().redactedAttributeCount(1).build()
        );

        // Stricter export allowlist: keeps only http.method, drops internal.debug
        DefaultRedactionPolicy strictExportPolicy = new DefaultRedactionPolicy(
            new AttributeAllowlist(Set.of("http.method")),
            Set.of(),
            null,
            64
        );

        Path exported = service.exportBundle(bundle, Path.of("incident-1.dse"), strictExportPolicy, 64 * 1024);
        assertThat(Files.exists(exported)).isTrue();

        EvidenceBundle imported = service.importBundle(Path.of("incident-1.dse"), paths.exportsDir(), 64 * 1024);
        EvidenceEvent importedEvt = imported.events().get(0);
        assertThat(importedEvt.attributes()).containsOnlyKeys("http.method");
        assertThat(importedEvt.missingFields()).containsExactlyInAnyOrder("prior.redacted", "attribute:internal.debug");

        // Path traversal rejected
        assertThatThrownBy(() -> service.exportBundle(bundle, Path.of("../escape.dse"), strictExportPolicy, 64 * 1024))
            .isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> service.importBundle(Path.of("../escape.dse"), paths.exportsDir(), 64 * 1024))
            .isInstanceOf(SecurityException.class);
    }
}
