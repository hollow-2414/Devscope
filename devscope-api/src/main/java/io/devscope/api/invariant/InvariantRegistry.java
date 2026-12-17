package io.devscope.api.invariant;

import java.util.List;
import java.util.Optional;

/**
 * Explicit programmatic registry for {@link Invariant} definitions.
 * Rejects duplicate {@code (id, version)} pairs and never performs classpath scanning or
 * reflection-based instantiation.
 */
public interface InvariantRegistry {

    void register(Invariant invariant);

    Optional<Invariant> find(String id, String version);

    List<InvariantDescriptor> descriptors();

    List<Invariant> snapshot();
}
