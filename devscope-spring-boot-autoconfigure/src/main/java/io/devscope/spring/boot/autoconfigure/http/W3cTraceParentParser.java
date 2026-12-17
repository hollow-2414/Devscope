package io.devscope.spring.boot.autoconfigure.http;

import io.devscope.core.id.IdentifierValidator;

import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Validates and parses W3C {@code traceparent} headers ({@code 00-<traceId>-<spanId>-<flags>}).
 * Never fabricates a trace ID when absent or malformed.
 */
public final class W3cTraceParentParser {

    private W3cTraceParentParser() {
    }

    public static Optional<TraceContext> parse(String headerValue) {
        if (headerValue == null || headerValue.isBlank()) {
            return Optional.empty();
        }
        String trimmed = headerValue.trim();
        String[] parts = trimmed.split("-");
        if (parts.length != 4) {
            return Optional.empty();
        }
        String version = parts[0];
        String traceId = parts[1];
        String parentSpanId = parts[2];
        String flags = parts[3];
        if (!"00".equals(version) || flags.length() != 2) {
            return Optional.empty();
        }
        if (!IdentifierValidator.isValidTraceId(traceId) || !IdentifierValidator.isValidSpanId(parentSpanId)) {
            return Optional.empty();
        }
        return Optional.of(new TraceContext(traceId, parentSpanId));
    }

    public static String newLocalSpanId() {
        long val = ThreadLocalRandom.current().nextLong();
        if (val == 0L) {
            val = 1L;
        }
        return String.format("%016x", val);
    }

    public record TraceContext(String traceId, String parentSpanId) {
    }
}
