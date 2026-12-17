package io.devscope.storage.query;

/** Aggregate limits for one multi-bundle assembly request. */
public record AssemblyLimits(
    int maxBundles,
    int maxEvents,
    long maxDecodedPayloadBytes,
    int maxEventsPerBundle,
    long maxDecodedPayloadBytesPerBundle,
    int maxReplayAttempts,
    int maxRelationshipResolutionWork,
    int maxRelationshipDiagnostics
) {
    public static final int MAX_BUNDLES_HARD_CEILING = 1_024;
    public static final int MAX_EVENTS_HARD_CEILING = 100_000;
    public static final long MAX_DECODED_PAYLOAD_BYTES_HARD_CEILING = 512L * 1024L * 1024L;
    public static final int MAX_REPLAY_ATTEMPTS_HARD_CEILING = 1_024;
    public static final int MAX_RELATIONSHIP_WORK_HARD_CEILING = 1_000_000;
    public static final int MAX_RELATIONSHIP_DIAGNOSTICS_HARD_CEILING = 100_000;

    public AssemblyLimits(int maxBundles, int maxEvents, long maxDecodedPayloadBytes) {
        this(maxBundles, maxEvents, maxDecodedPayloadBytes, maxEvents, maxDecodedPayloadBytes,
            maxBundles, maxEvents, maxEvents);
    }

    public AssemblyLimits {
        if (maxBundles <= 0 || maxBundles > MAX_BUNDLES_HARD_CEILING) {
            throw new AssemblyValidationException("maxBundles must be between 1 and " + MAX_BUNDLES_HARD_CEILING);
        }
        if (maxEvents <= 0 || maxEvents > MAX_EVENTS_HARD_CEILING) {
            throw new AssemblyValidationException("maxEvents must be between 1 and " + MAX_EVENTS_HARD_CEILING);
        }
        if (maxDecodedPayloadBytes <= 0 || maxDecodedPayloadBytes > MAX_DECODED_PAYLOAD_BYTES_HARD_CEILING) {
            throw new AssemblyValidationException("maxDecodedPayloadBytes exceeds the bounded assembly ceiling");
        }
        if (maxEventsPerBundle <= 0 || maxEventsPerBundle > MAX_EVENTS_HARD_CEILING) {
            throw new AssemblyValidationException("maxEventsPerBundle exceeds the bounded assembly ceiling");
        }
        if (maxDecodedPayloadBytesPerBundle <= 0
            || maxDecodedPayloadBytesPerBundle > MAX_DECODED_PAYLOAD_BYTES_HARD_CEILING) {
            throw new AssemblyValidationException("maxDecodedPayloadBytesPerBundle exceeds the bounded assembly ceiling");
        }
        if (maxReplayAttempts <= 0 || maxReplayAttempts > MAX_REPLAY_ATTEMPTS_HARD_CEILING) {
            throw new AssemblyValidationException("maxReplayAttempts exceeds the bounded assembly ceiling");
        }
        if (maxRelationshipResolutionWork <= 0 || maxRelationshipResolutionWork > MAX_RELATIONSHIP_WORK_HARD_CEILING) {
            throw new AssemblyValidationException("maxRelationshipResolutionWork exceeds the bounded assembly ceiling");
        }
        if (maxRelationshipDiagnostics <= 0
            || maxRelationshipDiagnostics > MAX_RELATIONSHIP_DIAGNOSTICS_HARD_CEILING) {
            throw new AssemblyValidationException("maxRelationshipDiagnostics exceeds the bounded assembly ceiling");
        }
    }
}
