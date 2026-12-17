package io.devscope.storage.query;

import io.devscope.evidence.completeness.EvidenceCompleteness;
import io.devscope.evidence.model.EvidenceBundle;
import io.devscope.evidence.model.EvidenceEvent;
import io.devscope.evidence.model.EvidenceValidator;
import io.devscope.storage.config.PlatformStoragePathProvider;
import io.devscope.storage.index.LocalMetadataIndex;
import io.devscope.storage.retention.SegmentPinRegistry;
import io.devscope.storage.retention.StorageHealthMetrics;
import io.devscope.storage.segment.RecordPayloadCodec;
import io.devscope.storage.segment.SegmentFormat;
import io.devscope.storage.segment.SegmentReader;
import io.devscope.storage.segment.SegmentRecovery;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Snapshot-consistent query and deterministic bundle replay service over local {@code .dse}
 * segments and {@link LocalMetadataIndex}.
 */
public final class EvidenceQueryService implements BoundedBundleReplaySource {

    private final PlatformStoragePathProvider paths;
    private final LocalMetadataIndex index;
    private final SegmentReader reader;
    private final RecordPayloadCodec codec;
    private final SegmentPinRegistry pinRegistry;
    private final StorageHealthMetrics metrics;
    private final List<SegmentRecovery.RecoveryWarning> recoveryWarnings;
    private final int maxResultsPerQuery;

    public EvidenceQueryService(
        PlatformStoragePathProvider paths,
        LocalMetadataIndex index,
        RecordPayloadCodec codec,
        SegmentPinRegistry pinRegistry,
        StorageHealthMetrics metrics,
        List<SegmentRecovery.RecoveryWarning> recoveryWarnings,
        int maxPayloadBytes,
        int maxResultsPerQuery
    ) {
        this.paths = Objects.requireNonNull(paths);
        this.index = Objects.requireNonNull(index);
        this.codec = Objects.requireNonNull(codec);
        this.pinRegistry = Objects.requireNonNull(pinRegistry);
        this.metrics = Objects.requireNonNull(metrics);
        this.recoveryWarnings = List.copyOf(Objects.requireNonNull(recoveryWarnings));
        this.reader = new SegmentReader(maxPayloadBytes);
        this.maxResultsPerQuery = maxResultsPerQuery;
    }

    public EvidenceQueryResult query(EvidenceQuery query) throws IOException {
        Objects.requireNonNull(query, "query must not be null");
        LocalMetadataIndex.IndexSnapshot snap = index.snapshot();
        int effectiveLimit = Math.min(query.limit(), maxResultsPerQuery);

        Cursor ceilingAndPosition = parseCursorOrInitialize(query.cursor(), snap);
        int[] candidates = selectCandidates(query, snap);
        int[] pageRows = new int[effectiveLimit];
        int pageCount = 0;
        boolean hasMore = false;

        for (int rowId : candidates) {
            if (!snap.isLive(rowId) || !isWithinCeiling(snap, rowId, ceilingAndPosition.ceilingSegId(), ceilingAndPosition.ceilingOffset())) {
                continue;
            }
            if (!isAfterCursor(snap, rowId, ceilingAndPosition.afterSegId(), ceilingAndPosition.afterOffset())) {
                continue;
            }
            if (!matchesFilters(snap, rowId, query)) {
                continue;
            }
            if (pageCount == effectiveLimit) {
                hasMore = true;
                break;
            }
            pageRows[pageCount++] = rowId;
        }

        Set<Long> neededSegments = new LinkedHashSet<>();
        for (int i = 0; i < pageCount; i++) {
            neededSegments.add(snap.segmentId(pageRows[i]));
        }

        List<EvidenceEvent> decodedEvents = new ArrayList<>(pageCount);
        try (SegmentPinRegistry.PinLease ignored = pinRegistry.pinSegments(neededSegments)) {
            for (int i = 0; i < pageCount; i++) {
                int rowId = pageRows[i];
                Path segPath = paths.segmentsDir().resolve(SegmentFormat.segmentFileName(snap.segmentId(rowId)));
                if (!Files.exists(segPath)) {
                    continue;
                }
                SegmentReader.RawSegmentRecord raw = reader.readRecordAt(segPath, snap.offset(rowId));
                decodedEvents.add(codec.decodeEvent(raw.payload()).event());
            }
        }

        Optional<String> nextCursor = Optional.empty();
        if (hasMore && pageCount > 0) {
            int last = pageRows[pageCount - 1];
            nextCursor = Optional.of(encodeCursor(
                snap.segmentId(last),
                snap.offset(last),
                ceilingAndPosition.ceilingSegId(),
                ceilingAndPosition.ceilingOffset()
            ));
        }

        StorageHealthMetrics.Snapshot mSnap = metrics.snapshot();
        EvidenceCompleteness completeness = EvidenceCompleteness.builder()
            .droppedEventCount(mSnap.totalRejectedWrites() + mSnap.droppedOnShutdown())
            .queueOverflowCount(mSnap.rejectedQueueFull())
            .stateSnapshotComplete(!hasMore && recoveryWarnings.isEmpty() && mSnap.totalRejectedWrites() == 0)
            .build();

        return new EvidenceQueryResult(decodedEvents, completeness, nextCursor, hasMore, recoveryWarnings);
    }

    /**
     * Replays a stored {@link EvidenceBundle} in its exact recorded event order, preserving
     * original completeness metadata adjusted for any storage drops or recovery warnings.
     */
    public Optional<EvidenceBundle> replayBundle(String bundleId) throws IOException {
        Objects.requireNonNull(bundleId, "bundleId must not be null");
        LocalMetadataIndex.IndexSnapshot snap = index.snapshot();
        Optional<LocalMetadataIndex.BundleLocation> metaLocOpt = snap.findBundleMeta(bundleId);
        int[] entryRows = snap.rowsForBundleId(bundleId);
        if (metaLocOpt.isEmpty() && entryRows.length == 0) {
            return Optional.empty();
        }

        Set<Long> neededSegments = new LinkedHashSet<>();
        metaLocOpt.ifPresent(loc -> neededSegments.add(loc.segmentId()));
        for (int rowId : entryRows) {
            neededSegments.add(snap.segmentId(rowId));
        }

        List<EvidenceEvent> events = new ArrayList<>(entryRows.length);
        EvidenceBundle metaBundle = null;

        try (SegmentPinRegistry.PinLease ignored = pinRegistry.pinSegments(neededSegments)) {
            if (metaLocOpt.isPresent()) {
                LocalMetadataIndex.BundleLocation loc = metaLocOpt.get();
                Path segPath = paths.segmentsDir().resolve(SegmentFormat.segmentFileName(loc.segmentId()));
                if (Files.exists(segPath)) {
                    SegmentReader.RawSegmentRecord rawMeta = reader.readRecordAt(segPath, loc.offset());
                    metaBundle = codec.decodeBundleMeta(rawMeta.payload());
                }
            }
            for (int rowId : entryRows) {
                Path segPath = paths.segmentsDir().resolve(SegmentFormat.segmentFileName(snap.segmentId(rowId)));
                if (!Files.exists(segPath)) {
                    continue;
                }
                SegmentReader.RawSegmentRecord raw = reader.readRecordAt(segPath, snap.offset(rowId));
                events.add(codec.decodeEvent(raw.payload()).event());
            }
        }

        StorageHealthMetrics.Snapshot mSnap = metrics.snapshot();
        EvidenceCompleteness baseComp = metaBundle != null
            ? metaBundle.completeness()
            : EvidenceCompleteness.builder().build();

        EvidenceCompleteness effectiveComp = new EvidenceCompleteness(
            baseComp.expectedSources(),
            baseComp.observedSources(),
            baseComp.missingSources(),
            baseComp.droppedEventCount() + mSnap.totalRejectedWrites() + mSnap.droppedOnShutdown(),
            baseComp.queueOverflowCount() + mSnap.rejectedQueueFull(),
            baseComp.samplingApplied(),
            baseComp.truncatedAttributeCount(),
            baseComp.redactedAttributeCount(),
            baseComp.unsupportedEventCount(),
            baseComp.clockUncertainty(),
            baseComp.transactionBoundaryKnown(),
            baseComp.correlationKnown(),
            baseComp.stateSnapshotComplete() && recoveryWarnings.isEmpty() && mSnap.totalRejectedWrites() == 0
        );

        String schemaVer = metaBundle != null ? metaBundle.schemaVersion() : "1";
        java.time.Instant createdAt = metaBundle != null
            ? metaBundle.createdAt()
            : (events.isEmpty() ? java.time.Instant.EPOCH : events.get(0).timing().observedAt());

        return Optional.of(new EvidenceBundle(schemaVer, bundleId, createdAt, events, effectiveComp));
    }

    /**
     * Replays one bundle with explicit event and record-payload limits. Unlike the historical
     * replayBundle method, this path never skips unavailable or malformed records and never
     * exposes a partially decoded bundle.
     */
    @Override
    public BoundedBundleReplay replayBundle(String bundleId, ReplayBudget budget) throws IOException {
        Objects.requireNonNull(bundleId, "bundleId must not be null");
        Objects.requireNonNull(budget, "budget must not be null");

        LocalMetadataIndex.IndexSnapshot snap = index.snapshot();
        Optional<LocalMetadataIndex.BundleLocation> metaLocOpt = snap.findBundleMeta(bundleId);
        int[] entryRows = snap.rowsForBundleId(bundleId);
        if (metaLocOpt.isEmpty() && entryRows.length == 0) {
            return BoundedBundleReplay.notFound();
        }
        if (entryRows.length > budget.maxEvents()) {
            return BoundedBundleReplay.failed(
                BundleReplayStatus.LIMIT_EXCEEDED,
                new ReplayFailure(ReplayFailure.Kind.LIMIT_EXCEEDED,
                    "Indexed event count exceeds replay budget"),
                entryRows.length, 0
            );
        }
        if (metaLocOpt.isEmpty()) {
            return BoundedBundleReplay.failed(
                BundleReplayStatus.INVALID,
                new ReplayFailure(ReplayFailure.Kind.INVALID,
                    "Bundle metadata is missing for indexed events"),
                entryRows.length, 0
            );
        }

        Set<Long> neededSegments = new LinkedHashSet<>();
        neededSegments.add(metaLocOpt.get().segmentId());
        for (int rowId : entryRows) {
            neededSegments.add(snap.segmentId(rowId));
        }

        List<EvidenceEvent> events = new ArrayList<>(entryRows.length);
        EvidenceBundle metaBundle;
        long decodedBytes = 0L;
        try (SegmentPinRegistry.PinLease ignored = pinRegistry.pinSegments(neededSegments)) {
            for (long segmentId : neededSegments) {
                Path path = paths.segmentsDir().resolve(SegmentFormat.segmentFileName(segmentId));
                if (!Files.exists(path)) {
                    return unavailable(entryRows.length, decodedBytes,
                        "Required segment is unavailable: " + segmentId);
                }
            }

            LocalMetadataIndex.BundleLocation metaLoc = metaLocOpt.get();
            Path metaPath = paths.segmentsDir().resolve(SegmentFormat.segmentFileName(metaLoc.segmentId()));
            SegmentReader.RawSegmentRecord rawMeta = reader.readRecordAt(metaPath, metaLoc.offset());
            if (rawMeta.recordType() != SegmentFormat.RECORD_TYPE_BUNDLE_META) {
                return invalid(entryRows.length, decodedBytes, "Indexed bundle metadata points to a non-metadata record");
            }
            decodedBytes = checkedPayloadBudget(decodedBytes, rawMeta.payload().length, budget);
            metaBundle = codec.decodeBundleMeta(rawMeta.payload());
            if (!bundleId.equals(metaBundle.bundleId())) {
                return invalid(entryRows.length, decodedBytes, "Bundle metadata identifier does not match request");
            }

            for (int rowId : entryRows) {
                Path eventPath = paths.segmentsDir().resolve(SegmentFormat.segmentFileName(snap.segmentId(rowId)));
                SegmentReader.RawSegmentRecord raw = reader.readRecordAt(eventPath, snap.offset(rowId));
                if (raw.recordType() != SegmentFormat.RECORD_TYPE_EVENT) {
                    return invalid(entryRows.length, decodedBytes, "Indexed event row points to a non-event record");
                }
                decodedBytes = checkedPayloadBudget(decodedBytes, raw.payload().length, budget);
                RecordPayloadCodec.StoredEventRecord decoded = codec.decodeEvent(raw.payload());
                if (!bundleId.equals(decoded.bundleId())) {
                    return invalid(entryRows.length, decodedBytes, "Event record identifier does not match request");
                }
                events.add(decoded.event());
            }
        } catch (ReplayLimitException ex) {
            return BoundedBundleReplay.failed(
                BundleReplayStatus.LIMIT_EXCEEDED,
                new ReplayFailure(ReplayFailure.Kind.LIMIT_EXCEEDED, ex.getMessage()),
                entryRows.length, decodedBytes
            );
        } catch (SegmentFormat.CorruptSegmentException | IllegalArgumentException ex) {
            return invalid(entryRows.length, decodedBytes, boundedMessage(ex, "Invalid bundle record"));
        } catch (java.nio.file.NoSuchFileException | java.io.FileNotFoundException ex) {
            return unavailable(entryRows.length, decodedBytes, "Required bundle record is unavailable");
        } catch (IOException ex) {
            return BoundedBundleReplay.failed(
                BundleReplayStatus.UNCLASSIFIED_FAILURE,
                new ReplayFailure(ReplayFailure.Kind.UNCLASSIFIED, boundedMessage(ex, "Bundle replay failed")),
                entryRows.length, decodedBytes
            );
        } catch (RuntimeException ex) {
            return invalid(entryRows.length, decodedBytes, boundedMessage(ex, "Invalid bundle evidence"));
        }

        if (events.size() != entryRows.length) {
            return invalid(entryRows.length, decodedBytes, "Indexed event count does not match decoded records");
        }
        EvidenceCompleteness effectiveComp = effectiveCompleteness(metaBundle.completeness());
        EvidenceBundle replayed = new EvidenceBundle(
            metaBundle.schemaVersion(), bundleId, metaBundle.createdAt(), events, effectiveComp
        );
        try {
            new EvidenceValidator().validateBundle(replayed);
        } catch (RuntimeException ex) {
            return invalid(entryRows.length, decodedBytes, boundedMessage(ex, "Replayed bundle failed validation"));
        }
        return BoundedBundleReplay.replayed(replayed, events.size(), decodedBytes);
    }

    private EvidenceCompleteness effectiveCompleteness(EvidenceCompleteness baseComp) {
        StorageHealthMetrics.Snapshot mSnap = metrics.snapshot();
        return new EvidenceCompleteness(
            baseComp.expectedSources(), baseComp.observedSources(), baseComp.missingSources(),
            baseComp.droppedEventCount() + mSnap.totalRejectedWrites() + mSnap.droppedOnShutdown(),
            baseComp.queueOverflowCount() + mSnap.rejectedQueueFull(), baseComp.samplingApplied(),
            baseComp.truncatedAttributeCount(), baseComp.redactedAttributeCount(), baseComp.unsupportedEventCount(),
            baseComp.clockUncertainty(), baseComp.transactionBoundaryKnown(), baseComp.correlationKnown(),
            baseComp.stateSnapshotComplete() && recoveryWarnings.isEmpty() && mSnap.totalRejectedWrites() == 0
        );
    }

    private static long checkedPayloadBudget(long current, int payloadLength, ReplayBudget budget) {
        if (payloadLength < 0 || current > budget.maxDecodedPayloadBytes() - payloadLength) {
            throw new ReplayLimitException("Decoded record-payload byte budget exceeded");
        }
        return current + payloadLength;
    }

    private static BoundedBundleReplay unavailable(int events, long bytes, String message) {
        return BoundedBundleReplay.failed(BundleReplayStatus.UNAVAILABLE,
            new ReplayFailure(ReplayFailure.Kind.UNAVAILABLE, message), events, bytes);
    }

    private static BoundedBundleReplay invalid(int events, long bytes, String message) {
        return BoundedBundleReplay.failed(BundleReplayStatus.INVALID,
            new ReplayFailure(ReplayFailure.Kind.INVALID, message), events, bytes);
    }

    private static String boundedMessage(Throwable failure, String fallback) {
        String message = failure.getMessage();
        if (message == null || message.isBlank()) return fallback;
        return message.length() <= 512 ? message : message.substring(0, 512);
    }

    private static final class ReplayLimitException extends RuntimeException {
        private ReplayLimitException(String message) { super(message); }
    }

    private static int[] selectCandidates(EvidenceQuery query, LocalMetadataIndex.IndexSnapshot snap) {
        if (query.eventId().isPresent()) {
            Integer rowId = snap.rowForEventId(query.eventId().get());
            return rowId == null ? new int[0] : new int[] { rowId };
        }
        if (query.bundleId().isPresent()) {
            return snap.rowsForBundleId(query.bundleId().get());
        }
        if (query.traceId().isPresent()) {
            return snap.rowsForTraceId(query.traceId().get());
        }
        if (query.transactionId().isPresent()) {
            return snap.rowsForTransactionId(query.transactionId().get());
        }
        if (query.correlationId().isPresent()) {
            return snap.rowsForCorrelationId(query.correlationId().get());
        }
        if (query.entityId().isPresent()) {
            return snap.rowsForEntityId(query.entityId().get());
        }
        return snap.orderedRowIds();
    }

    private static boolean matchesFilters(LocalMetadataIndex.IndexSnapshot snap, int rowId, EvidenceQuery query) {
        if (query.eventId().isPresent() && !query.eventId().get().equals(snap.eventId(rowId))) {
            return false;
        }
        if (query.bundleId().isPresent() && !query.bundleId().get().equals(snap.bundleId(rowId))) {
            return false;
        }
        if (query.traceId().isPresent() && !query.traceId().get().equals(snap.traceId(rowId))) {
            return false;
        }
        if (query.transactionId().isPresent() && !query.transactionId().get().equals(snap.transactionId(rowId))) {
            return false;
        }
        if (query.correlationId().isPresent() && !query.correlationId().get().equals(snap.correlationId(rowId))) {
            return false;
        }
        if (query.entityType().isPresent() && !query.entityType().get().equals(snap.entityType(rowId))) {
            return false;
        }
        if (query.entityId().isPresent() && !query.entityId().get().equals(snap.entityId(rowId))) {
            return false;
        }
        if (query.eventType().isPresent() && query.eventType().get() != snap.eventType(rowId)) {
            return false;
        }
        if (query.serviceName().isPresent() && !query.serviceName().get().equals(snap.serviceName(rowId))) {
            return false;
        }
        if (query.fromObservedAt().isPresent() && snap.observedAt(rowId).isBefore(query.fromObservedAt().get())) {
            return false;
        }
        if (query.toObservedAt().isPresent() && snap.observedAt(rowId).isAfter(query.toObservedAt().get())) {
            return false;
        }
        return true;
    }

    private static Cursor parseCursorOrInitialize(Optional<String> cursorOpt, LocalMetadataIndex.IndexSnapshot snap) {
        if (cursorOpt.isPresent()) {
            String[] parts = cursorOpt.get().split(":");
            if (parts.length != 4) {
                throw new IllegalArgumentException("Malformed pagination cursor");
            }
            return new Cursor(
                Long.parseLong(parts[0]),
                Long.parseLong(parts[1]),
                Long.parseLong(parts[2]),
                Long.parseLong(parts[3])
            );
        }
        int lastRowId = snap.lastOrderedRowId();
        if (lastRowId < 0) {
            return new Cursor(-1L, -1L, Long.MAX_VALUE, Long.MAX_VALUE);
        }
        return new Cursor(-1L, -1L, snap.segmentId(lastRowId), snap.offset(lastRowId));
    }

    private static boolean isWithinCeiling(LocalMetadataIndex.IndexSnapshot snap, int rowId, long ceilingSegId, long ceilingOffset) {
        if (snap.segmentId(rowId) < ceilingSegId) {
            return true;
        }
        return snap.segmentId(rowId) == ceilingSegId && snap.offset(rowId) <= ceilingOffset;
    }

    private static boolean isAfterCursor(LocalMetadataIndex.IndexSnapshot snap, int rowId, long afterSegId, long afterOffset) {
        if (afterSegId < 0) {
            return true;
        }
        if (snap.segmentId(rowId) > afterSegId) {
            return true;
        }
        return snap.segmentId(rowId) == afterSegId && snap.offset(rowId) > afterOffset;
    }

    private static String encodeCursor(long segId, long offset, long ceilingSegId, long ceilingOffset) {
        return segId + ":" + offset + ":" + ceilingSegId + ":" + ceilingOffset;
    }

    private record Cursor(long afterSegId, long afterOffset, long ceilingSegId, long ceilingOffset) {
    }
}
