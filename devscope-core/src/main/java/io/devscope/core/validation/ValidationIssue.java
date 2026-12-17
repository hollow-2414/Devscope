package io.devscope.core.validation;

import java.util.Objects;

/**
 * Immutable validation failure record identifying a structured error code, field path, and reason.
 */
public record ValidationIssue(
    ValidationErrorCode code,
    String field,
    String message
) {
    public ValidationIssue {
        Objects.requireNonNull(code, "code must not be null");
        Objects.requireNonNull(field, "field must not be null");
        Objects.requireNonNull(message, "message must not be null");
    }
}
