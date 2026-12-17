package io.devscope.storage.retention;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

/**
 * Reference-counted segment pin registry preventing retention from deleting segments
 * while an active query, replay, or export is reading them.
 */
public final class SegmentPinRegistry {

    private final ConcurrentHashMap<Long, AtomicInteger> pins = new ConcurrentHashMap<>();

    public PinLease pinSegments(Set<Long> segmentIds) {
        if (segmentIds == null || segmentIds.isEmpty()) {
            return () -> { };
        }
        Set<Long> uniqueIds = Set.copyOf(segmentIds);
        for (Long id : uniqueIds) {
            pins.computeIfAbsent(id, k -> new AtomicInteger(0)).incrementAndGet();
        }
        AtomicBoolean released = new AtomicBoolean(false);
        return () -> {
            if (released.compareAndSet(false, true)) {
                for (Long id : uniqueIds) {
                    pins.computeIfPresent(id, (k, count) -> {
                        int remaining = count.decrementAndGet();
                        return remaining <= 0 ? null : count;
                    });
                }
            }
        };
    }

    public boolean isPinned(long segmentId) {
        AtomicInteger count = pins.get(segmentId);
        return count != null && count.get() > 0;
    }

    public Set<Long> pinnedSegmentIds() {
        return pins.entrySet().stream()
            .filter(e -> e.getValue().get() > 0)
            .map(Map.Entry::getKey)
            .collect(Collectors.toUnmodifiableSet());
    }

    public interface PinLease extends AutoCloseable {
        @Override
        void close();
    }
}
