package io.devscope.api.invariant;

/**
 * Read-only partial-order query interface over normalized evidence events.
 */
public interface OrderingView {

    OrderingRelation compare(String eventIdA, String eventIdB);

    boolean hasContradiction();
}
