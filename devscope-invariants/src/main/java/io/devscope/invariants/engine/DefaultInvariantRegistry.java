package io.devscope.invariants.engine;

import io.devscope.api.invariant.Invariant;
import io.devscope.api.invariant.InvariantDescriptor;
import io.devscope.api.invariant.InvariantRegistry;
import io.devscope.core.id.IdentifierValidator;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Thread-safe programmatic {@link InvariantRegistry}. Rejects invalid IDs, versions, metadata,
 * and duplicate {@code (id, version)} pairs; never performs classpath scanning or reflection.
 */
public final class DefaultInvariantRegistry implements InvariantRegistry {

    private static final int MAX_ID_LENGTH = 128;

    private final Map<RuleKey, Invariant> invariants = new LinkedHashMap<>();

    @Override
    public synchronized void register(Invariant invariant) {
        Objects.requireNonNull(invariant, "invariant must not be null");
        String id = invariant.id();
        String version = invariant.version();
        if (!IdentifierValidator.isValidSafeIdentifier(id, MAX_ID_LENGTH)) {
            throw new IllegalArgumentException("Invalid invariant id: " + id);
        }
        if (!IdentifierValidator.isValidSafeIdentifier(version, MAX_ID_LENGTH)) {
            throw new IllegalArgumentException("Invalid invariant version: " + version);
        }
        // Descriptor validation verifies description, metadata, and requirements are valid
        invariant.descriptor();

        RuleKey key = new RuleKey(id, version);
        if (invariants.containsKey(key)) {
            throw new IllegalStateException(
                "Duplicate invariant registration for id='" + id + "', version='" + version + "'"
            );
        }
        invariants.put(key, invariant);
    }

    @Override
    public synchronized Optional<Invariant> find(String id, String version) {
        Objects.requireNonNull(id, "id must not be null");
        Objects.requireNonNull(version, "version must not be null");
        return Optional.ofNullable(invariants.get(new RuleKey(id, version)));
    }

    @Override
    public synchronized List<InvariantDescriptor> descriptors() {
        return invariants.values().stream()
            .map(Invariant::descriptor)
            .toList();
    }

    @Override
    public synchronized List<Invariant> snapshot() {
        return List.copyOf(invariants.values());
    }

    private record RuleKey(String id, String version) {
    }
}
