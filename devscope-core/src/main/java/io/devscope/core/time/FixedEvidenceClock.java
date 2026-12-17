package io.devscope.core.time;

import io.devscope.api.evidence.ClockSource;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Deterministic {@link EvidenceClock} for tests and replay scenarios.
 * Thread-safe.
 */
public final class FixedEvidenceClock implements EvidenceClock {

    private final AtomicReference<Instant> currentInstant;
    private final AtomicLong currentMonotonicNanos;
    private final ClockSource source;

    public FixedEvidenceClock(Instant initialInstant) {
        this(initialInstant, 0L, ClockSource.MONOTONIC_DERIVED);
    }

    public FixedEvidenceClock(Instant initialInstant, long initialMonotonicNanos, ClockSource source) {
        Objects.requireNonNull(initialInstant, "initialInstant must not be null");
        Objects.requireNonNull(source, "source must not be null");
        if (initialMonotonicNanos < 0L) {
            throw new IllegalArgumentException("initialMonotonicNanos must be >= 0");
        }
        this.currentInstant = new AtomicReference<>(initialInstant);
        this.currentMonotonicNanos = new AtomicLong(initialMonotonicNanos);
        this.source = source;
    }

    @Override
    public Instant now() {
        return currentInstant.get();
    }

    @Override
    public long monotonicTimeNanos() {
        return currentMonotonicNanos.get();
    }

    @Override
    public ClockSource clockSource() {
        return source;
    }

    public void advance(Duration duration) {
        Objects.requireNonNull(duration, "duration must not be null");
        if (duration.isNegative()) {
            throw new IllegalArgumentException("duration must not be negative");
        }
        currentInstant.updateAndGet(instant -> instant.plus(duration));
        currentMonotonicNanos.addAndGet(duration.toNanos());
    }
}
