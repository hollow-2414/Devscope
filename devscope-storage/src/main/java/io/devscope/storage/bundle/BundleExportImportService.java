package io.devscope.storage.bundle;

import io.devscope.core.privacy.RedactionPolicy;
import io.devscope.evidence.codec.CanonicalJsonEvidenceCodec;
import io.devscope.evidence.completeness.EvidenceCompleteness;
import io.devscope.evidence.model.EvidenceAttributeSanitizer;
import io.devscope.evidence.model.EvidenceBundle;
import io.devscope.evidence.model.EvidenceEvent;
import io.devscope.storage.config.PlatformStoragePathProvider;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * Symlink-safe, traversal-safe bundle export and import service that re-applies
 * {@link RedactionPolicy} on export while preserving existing {@code missingFields} markers.
 */
public final class BundleExportImportService {

    private final PlatformStoragePathProvider paths;
    private final CanonicalJsonEvidenceCodec codec;

    public BundleExportImportService(PlatformStoragePathProvider paths, CanonicalJsonEvidenceCodec codec) {
        this.paths = Objects.requireNonNull(paths, "paths must not be null");
        this.codec = Objects.requireNonNull(codec, "codec must not be null");
    }

    public Path exportBundle(
        EvidenceBundle bundle,
        Path relativeTarget,
        RedactionPolicy exportRedactionPolicy,
        int maxExportBytes
    ) throws IOException {
        Objects.requireNonNull(bundle, "bundle must not be null");
        Objects.requireNonNull(relativeTarget, "relativeTarget must not be null");
        Objects.requireNonNull(exportRedactionPolicy, "exportRedactionPolicy must not be null");
        if (maxExportBytes <= 0) {
            throw new IllegalArgumentException("maxExportBytes must be > 0");
        }

        Path targetPath = PlatformStoragePathProvider.resolveSafeChildPath(paths.exportsDir(), relativeTarget);
        if (targetPath.getParent() != null) {
            Files.createDirectories(targetPath.getParent());
        }

        int extraRedacted = 0;
        int extraTruncated = 0;
        List<EvidenceEvent> sanitizedEvents = new ArrayList<>(bundle.events().size());
        for (EvidenceEvent event : bundle.events()) {
            EvidenceAttributeSanitizer.SanitizationResult res =
                EvidenceAttributeSanitizer.sanitize(event.attributes(), exportRedactionPolicy);
            extraRedacted += res.redactedCount();
            extraTruncated += res.truncatedCount();
            Set<String> mergedMissing = new TreeSet<>(event.missingFields());
            mergedMissing.addAll(res.removedFieldMarkers());

            sanitizedEvents.add(new EvidenceEvent(
                event.schemaVersion(),
                event.eventId(),
                event.eventType(),
                event.timing(),
                event.service(),
                event.execution(),
                event.operation(),
                res.attributes(),
                event.provenance(),
                event.relationships(),
                event.eventCompleteness(),
                mergedMissing
            ));
        }

        EvidenceCompleteness orig = bundle.completeness();
        EvidenceCompleteness exportComp = new EvidenceCompleteness(
            orig.expectedSources(),
            orig.observedSources(),
            orig.missingSources(),
            orig.droppedEventCount(),
            orig.queueOverflowCount(),
            orig.samplingApplied(),
            orig.truncatedAttributeCount() + extraTruncated,
            orig.redactedAttributeCount() + extraRedacted,
            orig.unsupportedEventCount(),
            orig.clockUncertainty(),
            orig.transactionBoundaryKnown(),
            orig.correlationKnown(),
            orig.stateSnapshotComplete()
        );

        EvidenceBundle exportBundle = new EvidenceBundle(
            bundle.schemaVersion(),
            bundle.bundleId(),
            bundle.createdAt(),
            sanitizedEvents,
            exportComp
        );

        byte[] bytes = codec.serializeBundle(exportBundle).getBytes(StandardCharsets.UTF_8);
        if (bytes.length > maxExportBytes) {
            throw new IllegalArgumentException(
                "Exported bundle size " + bytes.length + " exceeds maxExportBytes " + maxExportBytes
            );
        }

        Path tmp = targetPath.resolveSibling(targetPath.getFileName() + ".tmp");
        Files.write(tmp, bytes);
        try {
            Files.move(tmp, targetPath, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, targetPath, StandardCopyOption.REPLACE_EXISTING);
        }
        PlatformStoragePathProvider.restrictToOwnerOnly(targetPath, false);
        return targetPath;
    }

    public EvidenceBundle importBundle(Path candidatePath, Path allowedRoot, int maxImportBytes) throws IOException {
        Objects.requireNonNull(candidatePath, "candidatePath must not be null");
        Objects.requireNonNull(allowedRoot, "allowedRoot must not be null");
        if (maxImportBytes <= 0) {
            throw new IllegalArgumentException("maxImportBytes must be > 0");
        }

        Path safePath = PlatformStoragePathProvider.resolveSafeChildPath(allowedRoot, candidatePath);
        if (!Files.exists(safePath, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(safePath)) {
            throw new SecurityException("Import path does not exist or is a symlink: " + safePath);
        }
        long size = Files.size(safePath);
        if (size > maxImportBytes) {
            throw new IllegalArgumentException(
                "Import bundle size " + size + " exceeds maxImportBytes " + maxImportBytes
            );
        }
        String json = Files.readString(safePath, StandardCharsets.UTF_8);
        return codec.deserializeBundle(json);
    }
}
