package io.devscope.storage.query;

import java.util.Objects;

/** A bounded, non-payload description of why a replay did not produce a bundle. */
public record ReplayFailure(Kind kind, String message) {
    public ReplayFailure {
        Objects.requireNonNull(kind, "kind must not be null");
        Objects.requireNonNull(message, "message must not be null");
        if (message.isBlank() || message.length() > 512) {
            throw new IllegalArgumentException("message must be non-blank and at most 512 characters");
        }
    }

    public enum Kind {
        UNAVAILABLE,
        INVALID,
        LIMIT_EXCEEDED,
        UNCLASSIFIED,
        NOT_ATTEMPTED
    }
}
