package io.devscope.core.privacy;

/**
 * Action recorded when applying a {@link RedactionPolicy}.
 */
public enum RedactionAction {
    KEPT,
    REDACTED_SENSITIVE_KEY,
    DROPPED_NOT_ALLOWLISTED,
    TRUNCATED,
    TOKENIZED
}
