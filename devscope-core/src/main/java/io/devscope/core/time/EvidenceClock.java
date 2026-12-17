package io.devscope.core.time;

import io.devscope.api.evidence.ClockSource;

import java.time.Instant;

/**
 * Time abstraction providing wall-clock observation timestamps and local monotonic readings
 * so tests and deterministic replay do not rely on wall-clock sleeps.
 */
public interface EvidenceClock {

    Instant now();

    long monotonicTimeNanos();

    ClockSource clockSource();
}
