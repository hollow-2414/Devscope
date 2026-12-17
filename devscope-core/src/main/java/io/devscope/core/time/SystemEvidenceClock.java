package io.devscope.core.time;

import io.devscope.api.evidence.ClockSource;

import java.time.Clock;
import java.time.Instant;
import java.util.Objects;

/**
 * Production {@link EvidenceClock} backed by a {@link Clock} and {@link System#nanoTime()}.
 * Thread-safe when backed by a thread-safe {@link Clock}.
 */
public final class SystemEvidenceClock implements EvidenceClock {

    private final Clock clock;
    private final long originNanoTime;

    public SystemEvidenceClock() {
        this(Clock.systemUTC());
    }

    public SystemEvidenceClock(Clock clock) {
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.originNanoTime = System.nanoTime();
    }

    @Override
    public Instant now() {
        return clock.instant();
    }

    @Override
    public long monotonicTimeNanos() {
        return Math.max(0L, System.nanoTime() - originNanoTime);
    }

    @Override
    public ClockSource clockSource() {
        return ClockSource.SYSTEM;
    }
}
