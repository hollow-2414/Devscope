package io.devscope.storage.retention;

import io.devscope.storage.config.StorageConfig;
import io.devscope.storage.index.LocalMetadataIndex;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * Enforces {@code maxTotalBytes} and {@code maxAge} retention policies on closed {@code .dse}
 * segments, skipping any segment currently pinned by {@link SegmentPinRegistry}.
 */
public final class RetentionEnforcer {

    private final StorageConfig config;
    private final SegmentPinRegistry pinRegistry;
    private final LocalMetadataIndex index;
    private final StorageHealthMetrics metrics;

    public RetentionEnforcer(
        StorageConfig config,
        SegmentPinRegistry pinRegistry,
        LocalMetadataIndex index,
        StorageHealthMetrics metrics
    ) {
        this.config = Objects.requireNonNull(config);
        this.pinRegistry = Objects.requireNonNull(pinRegistry);
        this.index = Objects.requireNonNull(index);
        this.metrics = Objects.requireNonNull(metrics);
    }

    public int enforce(List<ClosedSegmentInfo> closedSegments, Instant now) throws IOException {
        Objects.requireNonNull(closedSegments, "closedSegments must not be null");
        Objects.requireNonNull(now, "now must not be null");

        List<ClosedSegmentInfo> sorted = new ArrayList<>(closedSegments);
        sorted.sort(Comparator.comparingLong(ClosedSegmentInfo::segmentId));

        long totalBytes = 0L;
        for (ClosedSegmentInfo seg : sorted) {
            if (Files.exists(seg.path())) {
                totalBytes += Files.size(seg.path());
            }
        }

        int deleted = 0;
        Instant ageCutoff = now.minus(config.maxAge());

        for (ClosedSegmentInfo seg : sorted) {
            if (!Files.exists(seg.path())) {
                continue;
            }
            boolean expired = seg.createdAt().isBefore(ageCutoff);
            boolean overQuota = totalBytes > config.maxTotalBytes();
            if (!expired && !overQuota) {
                continue;
            }
            if (pinRegistry.isPinned(seg.segmentId())) {
                continue;
            }
            long size = Files.size(seg.path());
            if (Files.deleteIfExists(seg.path())) {
                totalBytes -= size;
                index.removeSegment(seg.segmentId());
                metrics.recordSegmentDeleted();
                deleted++;
            }
        }
        return deleted;
    }

    public record ClosedSegmentInfo(long segmentId, Path path, Instant createdAt) {
    }
}
