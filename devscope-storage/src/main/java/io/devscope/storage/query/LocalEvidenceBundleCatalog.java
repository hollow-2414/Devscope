package io.devscope.storage.query;

import io.devscope.evidence.model.EvidenceBundle;
import io.devscope.storage.index.LocalMetadataIndex;
import io.devscope.storage.retention.SegmentPinRegistry;
import io.devscope.storage.segment.RecordPayloadCodec;
import io.devscope.storage.segment.SegmentFormat;
import io.devscope.storage.segment.SegmentReader;
import io.devscope.storage.segment.SegmentRecovery;
import io.devscope.storage.config.PlatformStoragePathProvider;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** Catalog implementation over the immutable metadata index snapshots. */
public final class LocalEvidenceBundleCatalog implements EvidenceBundleCatalog {
    /** Versioned cursor format retains the full Instant precision used by catalog ordering. */
    private static final String CURSOR_PREFIX = "bc2.";

    private final PlatformStoragePathProvider paths;
    private final LocalMetadataIndex index;
    private final RecordPayloadCodec codec;
    private final SegmentPinRegistry pinRegistry;
    private final SegmentReader reader;
    private final Supplier<Map<String, BundleAvailability>> availability;
    private final Supplier<List<SegmentRecovery.RecoveryWarning>> warnings;
    private final BooleanSupplier open;

    public LocalEvidenceBundleCatalog(
        PlatformStoragePathProvider paths,
        LocalMetadataIndex index,
        RecordPayloadCodec codec,
        SegmentPinRegistry pinRegistry,
        int maxPayloadBytes,
        Supplier<Map<String, BundleAvailability>> availability,
        Supplier<List<SegmentRecovery.RecoveryWarning>> warnings,
        BooleanSupplier open
    ) {
        this.paths = Objects.requireNonNull(paths);
        this.index = Objects.requireNonNull(index);
        this.codec = Objects.requireNonNull(codec);
        this.pinRegistry = Objects.requireNonNull(pinRegistry);
        this.reader = new SegmentReader(maxPayloadBytes);
        this.availability = Objects.requireNonNull(availability);
        this.warnings = Objects.requireNonNull(warnings);
        this.open = Objects.requireNonNull(open);
    }

    @Override
    public BundleCatalogPage list(BundleCatalogRequest request) throws IOException {
        Objects.requireNonNull(request, "request must not be null");
        if (!open.getAsBoolean()) {
            throw new IOException("Evidence storage is closed or unavailable");
        }

        LocalMetadataIndex.IndexSnapshot snapshot = index.snapshot();
        Cursor cursor = request.cursor().map(value -> decodeCursor(value, request.limit())).orElse(null);
        if (cursor != null && cursor.snapshotVersion() != snapshot.version()) {
            throw new IOException("Stale bundle catalog cursor");
        }

        Map<String, BundleAvailability> states = availability.get();
        List<LocalMetadataIndex.BundleLocation> locations = snapshot.bundleMetas().values().stream()
            .filter(location -> states.containsKey(location.bundleId()))
            .sorted(Comparator.comparing(LocalMetadataIndex.BundleLocation::createdAt)
                .thenComparing(LocalMetadataIndex.BundleLocation::bundleId))
            .toList();

        List<LocalMetadataIndex.BundleLocation> selected = new ArrayList<>(request.limit() + 1);
        for (LocalMetadataIndex.BundleLocation location : locations) {
            if (cursor != null && compare(location, cursor.createdAt(), cursor.bundleId()) <= 0) {
                continue;
            }
            selected.add(location);
            if (selected.size() > request.limit()) {
                break;
            }
        }

        boolean hasMore = selected.size() > request.limit();
        if (hasMore) {
            selected = new ArrayList<>(selected.subList(0, request.limit()));
        }

        Set<Long> segments = selected.stream().map(LocalMetadataIndex.BundleLocation::segmentId).collect(java.util.stream.Collectors.toSet());
        List<BundleSummary> summaries = new ArrayList<>(selected.size());
        boolean retentionGap = false;
        try (SegmentPinRegistry.PinLease ignored = pinRegistry.pinSegments(segments)) {
            for (LocalMetadataIndex.BundleLocation location : selected) {
                Path segmentPath = paths.segmentsDir().resolve(SegmentFormat.segmentFileName(location.segmentId()));
                if (!Files.exists(segmentPath)) {
                    retentionGap = true;
                    continue;
                }
                summaries.add(readSummary(snapshot, location, states.get(location.bundleId())));
            }
        }

        Optional<String> next = Optional.empty();
        if (hasMore && !selected.isEmpty()) {
            LocalMetadataIndex.BundleLocation last = selected.get(selected.size() - 1);
            next = Optional.of(encodeCursor(snapshot.version(), request.limit(), last.createdAt(), last.bundleId()));
        }

        List<SegmentRecovery.RecoveryWarning> recoveryWarnings = List.copyOf(warnings.get());
        CatalogCompleteness completeness = retentionGap
            ? CatalogCompleteness.INCOMPLETE_RETENTION
            : recoveryWarnings.isEmpty() ? CatalogCompleteness.COMPLETE : CatalogCompleteness.INCOMPLETE_RECOVERY;
        return new BundleCatalogPage(summaries, next, hasMore, completeness, recoveryWarnings);
    }

    private BundleSummary readSummary(
        LocalMetadataIndex.IndexSnapshot snapshot,
        LocalMetadataIndex.BundleLocation location,
        BundleAvailability state
    ) throws IOException {
        Path path = paths.segmentsDir().resolve(SegmentFormat.segmentFileName(location.segmentId()));
        if (!Files.exists(path)) {
            throw new IOException("Bundle metadata segment is unavailable: " + location.segmentId());
        }
        try {
            SegmentReader.RawSegmentRecord raw = reader.readRecordAt(path, location.offset());
            EvidenceBundle meta = codec.decodeBundleMeta(raw.payload());
            int count = snapshot.rowsForBundleId(location.bundleId()).length;
            return new BundleSummary(
                meta.bundleId(), meta.createdAt(), meta.schemaVersion(), meta.completeness(),
                OptionalInt.of(count), state
            );
        } catch (RuntimeException ex) {
            throw new IOException("Invalid bundle metadata for " + location.bundleId(), ex);
        }
    }

    private static int compare(LocalMetadataIndex.BundleLocation location, Instant createdAt, String bundleId) {
        int time = location.createdAt().compareTo(createdAt);
        return time != 0 ? time : location.bundleId().compareTo(bundleId);
    }

    private static String encodeCursor(long version, int limit, Instant createdAt, String bundleId) {
        String payload = version + "|" + limit + "|" + createdAt.getEpochSecond()
            + "|" + createdAt.getNano() + "|" + bundleId;
        String encoded = java.util.Base64.getUrlEncoder().withoutPadding()
            .encodeToString(payload.getBytes(StandardCharsets.UTF_8));
        return CURSOR_PREFIX + encoded + "." + digest(encoded);
    }

    private static Cursor decodeCursor(String value, int expectedLimit) {
        if (value == null || !value.startsWith(CURSOR_PREFIX)) {
            throw new IllegalArgumentException("Malformed bundle catalog cursor");
        }
        String rest = value.substring(CURSOR_PREFIX.length());
        int dot = rest.lastIndexOf('.');
        if (dot <= 0 || !digest(rest.substring(0, dot)).equals(rest.substring(dot + 1))) {
            throw new IllegalArgumentException("Invalid bundle catalog cursor integrity");
        }
        try {
            String payload = new String(java.util.Base64.getUrlDecoder().decode(rest.substring(0, dot)), StandardCharsets.UTF_8);
            String[] parts = payload.split("\\|", -1);
            if (parts.length != 5) throw new IllegalArgumentException();
            int limit = Integer.parseInt(parts[1]);
            if (limit != expectedLimit) throw new IllegalArgumentException("Cursor limit mismatch");
            return new Cursor(Long.parseLong(parts[0]), limit,
                Instant.ofEpochSecond(Long.parseLong(parts[2]), Integer.parseInt(parts[3])), parts[4]);
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException("Malformed bundle catalog cursor", ex);
        }
    }

    private static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private record Cursor(long snapshotVersion, int limit, Instant createdAt, String bundleId) { }
}
