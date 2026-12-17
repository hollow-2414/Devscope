package io.devscope.core.id;

import java.util.UUID;

/**
 * Random UUID-based {@link IdGenerator}. Thread-safe.
 */
public final class UuidIdGenerator implements IdGenerator {

    @Override
    public String newEventId() {
        return UUID.randomUUID().toString();
    }
}
