package io.devscope.spring.boot.autoconfigure.context;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Callable;

/**
 * Thread-local stack of active {@link ExecutionScope}s and {@link TxScope}s, with explicit
 * snapshot capture for async handoff via {@link #wrap(Runnable)} and {@link #wrap(Callable)}.
 */
public final class ExecutionScopeHolder {

    private static final ThreadLocal<Deque<ExecutionScope>> SCOPES = ThreadLocal.withInitial(ArrayDeque::new);
    private static final ThreadLocal<Deque<TxScope>> TX_SCOPES = ThreadLocal.withInitial(ArrayDeque::new);

    private ExecutionScopeHolder() {
    }

    public static void pushScope(ExecutionScope scope) {
        Objects.requireNonNull(scope, "scope must not be null");
        SCOPES.get().push(scope);
    }

    public static void popScope() {
        Deque<ExecutionScope> stack = SCOPES.get();
        if (!stack.isEmpty()) {
            stack.pop();
        }
        if (stack.isEmpty()) {
            SCOPES.remove();
        }
    }

    public static Optional<ExecutionScope> currentScope() {
        Deque<ExecutionScope> stack = SCOPES.get();
        return stack.isEmpty() ? Optional.empty() : Optional.of(stack.peek());
    }

    public static void pushTransaction(TxScope txScope) {
        Objects.requireNonNull(txScope, "txScope must not be null");
        TX_SCOPES.get().push(txScope);
    }

    public static Optional<TxScope> currentTransaction() {
        Deque<TxScope> stack = TX_SCOPES.get();
        return stack.isEmpty() ? Optional.empty() : Optional.of(stack.peek());
    }

    public static Optional<TxScope> popTransaction() {
        Deque<TxScope> stack = TX_SCOPES.get();
        if (stack.isEmpty()) {
            TX_SCOPES.remove();
            return Optional.empty();
        }
        TxScope popped = stack.pop();
        if (stack.isEmpty()) {
            TX_SCOPES.remove();
        }
        return Optional.of(popped);
    }

    public static boolean isEmpty() {
        return SCOPES.get().isEmpty() && TX_SCOPES.get().isEmpty();
    }

    public static void clearAll() {
        SCOPES.remove();
        TX_SCOPES.remove();
    }

    /**
     * Captures the current {@link ExecutionScope} (excluding thread-bound {@link TxScope},
     * which does not span threads) and restores it on the target async thread.
     */
    public static Runnable wrap(Runnable task) {
        Objects.requireNonNull(task, "task must not be null");
        Optional<ExecutionScope> captured = currentScope();
        if (captured.isEmpty()) {
            return task;
        }
        ExecutionScope scope = captured.get();
        return () -> {
            pushScope(scope);
            try {
                task.run();
            } finally {
                popScope();
            }
        };
    }

    public static <V> Callable<V> wrap(Callable<V> task) {
        Objects.requireNonNull(task, "task must not be null");
        Optional<ExecutionScope> captured = currentScope();
        if (captured.isEmpty()) {
            return task;
        }
        ExecutionScope scope = captured.get();
        return () -> {
            pushScope(scope);
            try {
                return task.call();
            } finally {
                popScope();
            }
        };
    }
}
