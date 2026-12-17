package io.devscope.storage.query;

import io.devscope.evidence.completeness.EvidenceCompleteness;
import io.devscope.evidence.model.EvidenceBundle;
import io.devscope.evidence.model.EvidenceEvent;
import io.devscope.evidence.model.EvidenceRelationship;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Sequential, explicit, bounded assembly over replaceable bundle replay sources. */
public final class BoundedMultiBundleEvidenceAssembler {
    private final BoundedBundleReplaySource source;

    public BoundedMultiBundleEvidenceAssembler(BoundedBundleReplaySource source) {
        this.source = Objects.requireNonNull(source, "source must not be null");
    }

    public MultiBundleEvidenceAssembly assemble(MultiBundleEvidenceRequest request) {
        if (request == null) {
            throw new AssemblyValidationException("request must not be null");
        }

        AssemblyLimits limits = request.limits();
        List<BundleAssemblyResult> results = new ArrayList<>(request.bundleIds().size());
        int remainingEvents = limits.maxEvents();
        long remainingBytes = limits.maxDecodedPayloadBytes();
        int consumedEvents = 0;
        long consumedBytes = 0L;
        boolean limitStopped = false;
        String stopReason = null;
        int attempts = 0;

        for (String bundleId : request.bundleIds()) {
            BoundedBundleReplay replay;
            if (limitStopped || remainingEvents == 0 || remainingBytes == 0 || attempts >= limits.maxReplayAttempts()) {
                replay = notAttemptedResult(stopReason == null ? "Aggregate assembly admission exhausted" : stopReason);
                limitStopped = true;
            } else {
                int reservedEvents = Math.min(remainingEvents, limits.maxEventsPerBundle());
                long reservedBytes = Math.min(remainingBytes, limits.maxDecodedPayloadBytesPerBundle());
                ReplayBudget budget = new ReplayBudget(reservedEvents, reservedBytes);
                attempts++;
                try {
                    replay = source.replayBundle(bundleId, budget);
                } catch (IOException ex) {
                    replay = BoundedBundleReplay.failed(
                        BundleReplayStatus.UNAVAILABLE,
                        new ReplayFailure(ReplayFailure.Kind.UNAVAILABLE, boundedMessage(ex, "Bundle replay unavailable")),
                        0, 0
                    );
                } catch (RuntimeException ex) {
                    replay = BoundedBundleReplay.failed(
                        BundleReplayStatus.UNCLASSIFIED_FAILURE,
                        new ReplayFailure(ReplayFailure.Kind.UNCLASSIFIED, boundedMessage(ex, "Bundle replay failed")),
                        0, 0
                    );
                }
                validateReplayIdentity(bundleId, replay);
                validateSourceCounters(replay, reservedEvents, reservedBytes);

                if (replay.status() == BundleReplayStatus.REPLAYED) {
                    consumedEvents = checkedAddEvents(consumedEvents, replay.eventCount());
                    consumedBytes = checkedAddBytes(consumedBytes, replay.decodedPayloadBytes());
                    remainingEvents -= replay.eventCount();
                    remainingBytes -= replay.decodedPayloadBytes();
                } else if (replay.status() != BundleReplayStatus.NOT_FOUND
                    && replay.status() != BundleReplayStatus.NOT_ATTEMPTED) {
                    // A zero counter does not prove that a failed source attempt did no work.
                    // Charge the reserved allowance conservatively in that dimension.
                    int chargedEvents = replay.eventCount() > 0
                        ? Math.min(replay.eventCount(), reservedEvents) : reservedEvents;
                    long chargedBytes = replay.decodedPayloadBytes() > 0
                        ? Math.min(replay.decodedPayloadBytes(), reservedBytes) : reservedBytes;
                    remainingEvents = Math.max(0, remainingEvents - chargedEvents);
                    remainingBytes = Math.max(0L, remainingBytes - chargedBytes);
                }
            }
            results.add(new BundleAssemblyResult(bundleId, replay));

            if (replay.status() == BundleReplayStatus.LIMIT_EXCEEDED
                || remainingEvents == 0 || remainingBytes == 0 || attempts >= limits.maxReplayAttempts()) {
                limitStopped = true;
                stopReason = replay.status() == BundleReplayStatus.LIMIT_EXCEEDED
                    ? "Source refused the replay allowance"
                    : attempts >= limits.maxReplayAttempts()
                    ? "Replay-attempt allowance exhausted" : "Aggregate assembly budget exhausted";
            }
        }

        int successful = (int) results.stream()
            .filter(result -> result.replay().status() == BundleReplayStatus.REPLAYED)
            .count();
        AggregateRequestedSetStatus requestedStatus = aggregateStatus(results, successful, limitStopped);
        AggregateEvidenceCompleteness completeness = aggregateCompleteness(results, successful);
        List<EvidenceBundle> bundles = results.stream()
            .map(BundleAssemblyResult::replay)
            .filter(replay -> replay.status() == BundleReplayStatus.REPLAYED)
            .flatMap(replay -> replay.bundle().stream())
            .toList();

        RelationshipResolutionResult relationshipResult = resolveRelationships(
            bundles, limits.maxRelationshipResolutionWork(), limits.maxRelationshipDiagnostics());
        DuplicateDiagnosticResult duplicateResult = duplicateDiagnostics(bundles, limits.maxRelationshipDiagnostics());

        return new MultiBundleEvidenceAssembly(
            request.bundleIds(), results, requestedStatus, completeness,
            WorkflowPopulationCompleteness.UNKNOWN,
            relationshipResult.resolutions(), duplicateResult.diagnostics(),
            bundles.stream().mapToInt(bundle -> bundle.events().size()).sum(),
            results.stream()
                .filter(result -> result.replay().status() == BundleReplayStatus.REPLAYED)
                .mapToLong(result -> result.replay().decodedPayloadBytes()).sum(),
            relationshipResult.complete(), relationshipResult.unprocessedCount(),
            duplicateResult.unreportedCount()
        );
    }

    private static AggregateRequestedSetStatus aggregateStatus(
        List<BundleAssemblyResult> results, int successful, boolean limitStopped
    ) {
        if (successful == results.size()) return AggregateRequestedSetStatus.REQUESTED_SET_REPLAYED;
        boolean anyUnavailable = results.stream().anyMatch(result ->
            result.replay().status() == BundleReplayStatus.UNAVAILABLE
                || result.replay().status() == BundleReplayStatus.UNCLASSIFIED_FAILURE);
        boolean onlyStorageFailures = results.stream().allMatch(result ->
            result.replay().status() == BundleReplayStatus.UNAVAILABLE
                || result.replay().status() == BundleReplayStatus.UNCLASSIFIED_FAILURE
                || result.replay().status() == BundleReplayStatus.NOT_ATTEMPTED);
        if (successful == 0 && anyUnavailable && onlyStorageFailures) {
            return AggregateRequestedSetStatus.STORAGE_UNAVAILABLE;
        }
        if (limitStopped) {
            return successful == 0
                ? AggregateRequestedSetStatus.REJECTED_BY_LIMIT
                : AggregateRequestedSetStatus.PARTIAL_REQUESTED_SET;
        }
        if (successful > 0) return AggregateRequestedSetStatus.PARTIAL_REQUESTED_SET;
        if (anyUnavailable && onlyStorageFailures) return AggregateRequestedSetStatus.STORAGE_UNAVAILABLE;
        return AggregateRequestedSetStatus.NO_REQUESTED_BUNDLES_AVAILABLE;
    }

    private static AggregateEvidenceCompleteness aggregateCompleteness(
        List<BundleAssemblyResult> results, int successful
    ) {
        boolean unknown = false;
        for (BundleAssemblyResult result : results) {
            if (result.replay().status() != BundleReplayStatus.REPLAYED) {
                // A failed or unavailable bundle does not prove that its evidence was
                // incomplete; its evidence quality is simply unknown to this assembly.
                unknown = true;
                continue;
            }
            EvidenceCompleteness completeness = result.replay().bundle().orElseThrow().completeness();
            if (knownIncomplete(completeness)) return AggregateEvidenceCompleteness.INCOMPLETE;
            unknown |= completeness.clockUncertainty()
                || !completeness.transactionBoundaryKnown()
                || !completeness.correlationKnown()
                || !completeness.stateSnapshotComplete();
        }
        return unknown ? AggregateEvidenceCompleteness.UNKNOWN
            : AggregateEvidenceCompleteness.COMPLETE_FOR_REQUESTED_EVIDENCE;
    }

    private static boolean knownIncomplete(EvidenceCompleteness completeness) {
        return !completeness.missingSources().isEmpty()
            || completeness.droppedEventCount() > 0
            || completeness.queueOverflowCount() > 0
            || completeness.samplingApplied()
            || completeness.truncatedAttributeCount() > 0
            || completeness.unsupportedEventCount() > 0;
    }

    private static DuplicateDiagnosticResult duplicateDiagnostics(List<EvidenceBundle> bundles, int maxDiagnostics) {
        Map<String, List<EventRef>> occurrences = occurrenceMap(bundles);
        List<DuplicateEventIdDiagnostic> diagnostics = new ArrayList<>();
        int unreported = 0;
        for (Map.Entry<String, List<EventRef>> occurrence : occurrences.entrySet()) {
            String eventId = occurrence.getKey();
            List<EventRef> refs = occurrence.getValue();
            if (refs.size() >= 2) {
                if (diagnostics.size() < maxDiagnostics) {
                    diagnostics.add(new DuplicateEventIdDiagnostic(eventId,
                        refs.stream().map(EventRef::bundleId).distinct().toList(), refs.size()));
                } else {
                    unreported++;
                }
            }
        }
        return new DuplicateDiagnosticResult(List.copyOf(diagnostics), unreported);
    }

    private static RelationshipResolutionResult resolveRelationships(
        List<EvidenceBundle> bundles, int maxWork, int maxDiagnostics
    ) {
        Map<String, List<EventRef>> occurrences = occurrenceMap(bundles);
        List<RelationshipResolution> resolutions = new ArrayList<>();
        int work = 0;
        int unprocessed = 0;
        for (EvidenceBundle bundle : bundles) {
            for (EvidenceEvent event : bundle.events()) {
                for (EvidenceRelationship relationship : event.relationships()) {
                    if (work++ >= maxWork || resolutions.size() >= maxDiagnostics) {
                        unprocessed++;
                        continue;
                    }
                    // EvidenceRelationship has no identity-scope field. A bare event ID is
                    // therefore not safely resolvable, even when one candidate is visible.
                    RelationshipResolutionStatus status = RelationshipResolutionStatus.UNKNOWN_SCOPE;
                    resolutions.add(new RelationshipResolution(
                        bundle.bundleId(), event.eventId(), relationship, status,
                        List.of()
                    ));
                }
            }
        }
        return new RelationshipResolutionResult(List.copyOf(resolutions), unprocessed == 0, unprocessed);
    }

    private static Map<String, List<EventRef>> occurrenceMap(List<EvidenceBundle> bundles) {
        Map<String, List<EventRef>> occurrences = new LinkedHashMap<>();
        for (EvidenceBundle bundle : bundles) {
            for (EvidenceEvent event : bundle.events()) {
                if (event.eventId() != null) {
                    occurrences.computeIfAbsent(event.eventId(), ignored -> new ArrayList<>())
                        .add(new EventRef(bundle.bundleId(), event));
                }
            }
        }
        return occurrences;
    }

    private static void validateReplayIdentity(String requestedBundleId, BoundedBundleReplay replay) {
        if (replay.status() != BundleReplayStatus.REPLAYED) return;
        EvidenceBundle bundle = replay.bundle().orElseThrow();
        if (!requestedBundleId.equals(bundle.bundleId())) {
            throw new IllegalStateException("Replay source returned a different bundle identity");
        }
        if (replay.eventCount() != bundle.events().size()) {
            throw new IllegalStateException("Replay source event count does not match returned evidence");
        }
    }

    private static void validateSourceCounters(BoundedBundleReplay replay, int reservedEvents, long reservedBytes) {
        if (replay.eventCount() < 0 || replay.decodedPayloadBytes() < 0) {
            throw new IllegalStateException("Replay source returned negative counters");
        }
        if (replay.decodedPayloadBytes() > reservedBytes) {
            throw new IllegalStateException("Replay source exceeded the remaining decoded-payload budget");
        }
        if (replay.status() == BundleReplayStatus.REPLAYED && replay.eventCount() > reservedEvents) {
            throw new IllegalStateException("Replay source exceeded the remaining event budget");
        }
        if (replay.status() == BundleReplayStatus.NOT_FOUND
            && (replay.eventCount() != 0 || replay.decodedPayloadBytes() != 0)) {
            throw new IllegalStateException("NOT_FOUND replay must report zero counters");
        }
    }

    private static BoundedBundleReplay notAttemptedResult(String message) {
        return BoundedBundleReplay.failed(BundleReplayStatus.NOT_ATTEMPTED,
            new ReplayFailure(ReplayFailure.Kind.NOT_ATTEMPTED, message), 0, 0);
    }

    private static int checkedAddEvents(int left, int right) {
        try {
            return Math.addExact(left, right);
        } catch (ArithmeticException ex) {
            throw new IllegalStateException("Aggregate event counter overflow", ex);
        }
    }

    private static long checkedAddBytes(long left, long right) {
        try {
            return Math.addExact(left, right);
        } catch (ArithmeticException ex) {
            throw new IllegalStateException("Aggregate payload counter overflow", ex);
        }
    }

    private static String boundedMessage(Throwable failure, String fallback) {
        String message = failure.getMessage();
        if (message == null || message.isBlank()) return fallback;
        return message.length() <= 512 ? message : message.substring(0, 512);
    }

    private record EventRef(String bundleId, EvidenceEvent event) { }
    private record RelationshipResolutionResult(
        List<RelationshipResolution> resolutions, boolean complete, int unprocessedCount
    ) { }
    private record DuplicateDiagnosticResult(List<DuplicateEventIdDiagnostic> diagnostics, int unreportedCount) { }
}
