package io.devscope.core.validation;

/**
 * Structured error codes for evidence schema, identifier, privacy, and serialization validation.
 */
public enum ValidationErrorCode {
    MISSING_MANDATORY_FIELD,
    INVALID_IDENTIFIER,
    INVALID_TIMESTAMP,
    UNSUPPORTED_SCHEMA_VERSION,
    MALFORMED_ATTRIBUTE,
    ATTRIBUTE_LIMIT_EXCEEDED,
    PAYLOAD_LIMIT_EXCEEDED,
    INVALID_RELATIONSHIP,
    DUPLICATE_EVENT_ID,
    MALFORMED_DOCUMENT
}
