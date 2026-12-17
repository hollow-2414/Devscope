package io.devscope.spring.boot.autoconfigure.capture;

import io.devscope.api.invariant.EnvironmentScope;
import io.devscope.invariants.diagnostics.DiagnosticProjector;
import io.devscope.invariants.investigation.InvestigationRequest;
import io.devscope.invariants.investigation.InvestigationResult;
import io.devscope.invariants.investigation.InvestigationService;

import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/** Bounded, asynchronous automatic evaluation for completed workflow bundles. */
public final class AutomaticWorkflowEvaluationHandler implements WorkflowEvaluationHandler, AutoCloseable {
    private final InvestigationService investigations;
    private final ExecutorService executor;
    private final Set<String> evaluated = java.util.concurrent.ConcurrentHashMap.newKeySet();

    public AutomaticWorkflowEvaluationHandler(
        InvestigationService investigations
    ) {
        this.investigations = investigations;
        this.executor = new java.util.concurrent.ThreadPoolExecutor(
            1, 1, 0L, java.util.concurrent.TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(64),
            runnable -> {
                Thread thread = Executors.defaultThreadFactory().newThread(runnable);
                thread.setDaemon(true);
                thread.setName("devscope-workflow-evaluator");
                return thread;
            },
            new java.util.concurrent.ThreadPoolExecutor.AbortPolicy());
    }

    @Override
    public void onPersisted(String bundleId) {
        if (!evaluated.add(bundleId)) {
            return;
        }
        try {
            executor.execute(() -> evaluate(bundleId));
        } catch (RejectedExecutionException ex) {
            evaluated.remove(bundleId);
            System.err.println("[DevScope] automatic evaluation was unavailable for bundle " + bundleId);
        }
    }

    private void evaluate(String bundleId) {
        try {
            InvestigationResult result = investigations.investigate(
                InvestigationRequest.byBundleId(bundleId, EnvironmentScope.PRODUCTION_SAFE));
            String status = result.projection()
                .map(DiagnosticProjector.Projection::status)
                .map(Enum::name)
                .orElse(result.outcome().name());
            System.out.println("[DevScope] automatic workflow result bundle=" + bundleId
                + " outcome=" + result.outcome() + " status=" + status);
            result.report().ifPresent(System.out::print);
            result.failure().ifPresent(failure ->
                System.err.println("[DevScope] automatic evaluation failure: " + failure));
        } catch (RuntimeException ex) {
            System.err.println("[DevScope] automatic evaluation failed for bundle "
                + bundleId + ": " + ex);
        }
    }

    @Override
    public void close() {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(2, java.util.concurrent.TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException ex) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}
