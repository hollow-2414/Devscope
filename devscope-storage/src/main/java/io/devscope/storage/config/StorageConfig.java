package io.devscope.storage.config;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Objects;

/**
 * Validated configuration for local {@code devscope-storage}.
 */
public record StorageConfig(
    Path baseDirectory,
    long maxSegmentSizeBytes,
    long maxTotalBytes,
    Duration maxAge,
    long minFreeDiskBytes,
    int maxWriteQueueCapacity,
    int maxWriteQueueEvents,
    int writeBatchSize,
    int maxResultsPerQuery,
    Duration shutdownFlushTimeout,
    SyncMode syncMode,
    DuplicateEventPolicy duplicateEventPolicy,
    int maxRecordPayloadBytes
) {
    public StorageConfig {
        Objects.requireNonNull(baseDirectory, "baseDirectory must not be null");
        requirePositive(maxSegmentSizeBytes, "maxSegmentSizeBytes");
        requirePositive(maxTotalBytes, "maxTotalBytes");
        Objects.requireNonNull(maxAge, "maxAge must not be null");
        if (maxAge.isNegative() || maxAge.isZero()) {
            throw new IllegalArgumentException("maxAge must be > 0");
        }
        if (minFreeDiskBytes < 0) {
            throw new IllegalArgumentException("minFreeDiskBytes must be >= 0");
        }
        requirePositive(maxWriteQueueCapacity, "maxWriteQueueCapacity");
        requirePositive(maxWriteQueueEvents, "maxWriteQueueEvents");
        requirePositive(writeBatchSize, "writeBatchSize");
        requirePositive(maxResultsPerQuery, "maxResultsPerQuery");
        Objects.requireNonNull(shutdownFlushTimeout, "shutdownFlushTimeout must not be null");
        if (shutdownFlushTimeout.isNegative()) {
            throw new IllegalArgumentException("shutdownFlushTimeout must be >= 0");
        }
        Objects.requireNonNull(syncMode, "syncMode must not be null");
        Objects.requireNonNull(duplicateEventPolicy, "duplicateEventPolicy must not be null");
        requirePositive(maxRecordPayloadBytes, "maxRecordPayloadBytes");
    }

    /**
     * Backward-compatible constructor defaulting {@code maxWriteQueueEvents} to {@code 16_384}.
     */
    public StorageConfig(
        Path baseDirectory,
        long maxSegmentSizeBytes,
        long maxTotalBytes,
        Duration maxAge,
        long minFreeDiskBytes,
        int maxWriteQueueCapacity,
        int writeBatchSize,
        int maxResultsPerQuery,
        Duration shutdownFlushTimeout,
        SyncMode syncMode,
        DuplicateEventPolicy duplicateEventPolicy,
        int maxRecordPayloadBytes
    ) {
        this(
            baseDirectory,
            maxSegmentSizeBytes,
            maxTotalBytes,
            maxAge,
            minFreeDiskBytes,
            maxWriteQueueCapacity,
            16_384,
            writeBatchSize,
            maxResultsPerQuery,
            shutdownFlushTimeout,
            syncMode,
            duplicateEventPolicy,
            maxRecordPayloadBytes
        );
    }

    public static Builder builder(Path baseDirectory) {
        return new Builder(baseDirectory);
    }

    private static void requirePositive(long value, String name) {
        if (value <= 0) {
            throw new IllegalArgumentException(name + " must be > 0");
        }
    }

    public static final class Builder {
        private final Path baseDirectory;
        private long maxSegmentSizeBytes = 16L * 1024L * 1024L;
        private long maxTotalBytes = 512L * 1024L * 1024L;
        private Duration maxAge = Duration.ofHours(24);
        private long minFreeDiskBytes = 1024L * 1024L;
        private int maxWriteQueueCapacity = 256;
        private int maxWriteQueueEvents = 16_384;
        private int writeBatchSize = 256;
        private int maxResultsPerQuery = 1000;
        private Duration shutdownFlushTimeout = Duration.ofSeconds(2);
        private SyncMode syncMode = SyncMode.BATCH_FLUSH;
        private DuplicateEventPolicy duplicateEventPolicy = DuplicateEventPolicy.IGNORE_IDEMPOTENT;
        private int maxRecordPayloadBytes = 64 * 1024;

        private Builder(Path baseDirectory) {
            this.baseDirectory = Objects.requireNonNull(baseDirectory, "baseDirectory must not be null");
        }

        public Builder maxSegmentSizeBytes(long maxSegmentSizeBytes) {
            this.maxSegmentSizeBytes = maxSegmentSizeBytes;
            return this;
        }

        public Builder maxTotalBytes(long maxTotalBytes) {
            this.maxTotalBytes = maxTotalBytes;
            return this;
        }

        public Builder maxAge(Duration maxAge) {
            this.maxAge = maxAge;
            return this;
        }

        public Builder minFreeDiskBytes(long minFreeDiskBytes) {
            this.minFreeDiskBytes = minFreeDiskBytes;
            return this;
        }

        public Builder maxWriteQueueCapacity(int maxWriteQueueCapacity) {
            this.maxWriteQueueCapacity = maxWriteQueueCapacity;
            return this;
        }

        public Builder maxWriteQueueEvents(int maxWriteQueueEvents) {
            this.maxWriteQueueEvents = maxWriteQueueEvents;
            return this;
        }

        public Builder writeBatchSize(int writeBatchSize) {
            this.writeBatchSize = writeBatchSize;
            return this;
        }

        public Builder maxResultsPerQuery(int maxResultsPerQuery) {
            this.maxResultsPerQuery = maxResultsPerQuery;
            return this;
        }

        public Builder shutdownFlushTimeout(Duration shutdownFlushTimeout) {
            this.shutdownFlushTimeout = shutdownFlushTimeout;
            return this;
        }

        public Builder syncMode(SyncMode syncMode) {
            this.syncMode = syncMode;
            return this;
        }

        public Builder duplicateEventPolicy(DuplicateEventPolicy duplicateEventPolicy) {
            this.duplicateEventPolicy = duplicateEventPolicy;
            return this;
        }

        public Builder maxRecordPayloadBytes(int maxRecordPayloadBytes) {
            this.maxRecordPayloadBytes = maxRecordPayloadBytes;
            return this;
        }

        public StorageConfig build() {
            return new StorageConfig(
                baseDirectory,
                maxSegmentSizeBytes,
                maxTotalBytes,
                maxAge,
                minFreeDiskBytes,
                maxWriteQueueCapacity,
                maxWriteQueueEvents,
                writeBatchSize,
                maxResultsPerQuery,
                shutdownFlushTimeout,
                syncMode,
                duplicateEventPolicy,
                maxRecordPayloadBytes
            );
        }
    }
}
