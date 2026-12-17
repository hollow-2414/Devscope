package io.devscope.storage.config;

/**
 * Policy when ingesting an {@code eventId} that already exists in the local index.
 * Conflicting payloads under the same {@code eventId} are always rejected.
 */
public enum DuplicateEventPolicy {
    IGNORE_IDEMPOTENT,
    REJECT_DUPLICATE
}
