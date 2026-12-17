package io.devscope.invariants.engine;

import io.devscope.api.invariant.EnvironmentScope;
import io.devscope.api.invariant.EvaluationBoundary;
import io.devscope.api.invariant.EvaluationReasonCode;
import io.devscope.api.invariant.EvaluationStatus;
import io.devscope.api.invariant.Invariant;
import io.devscope.api.invariant.InvariantEvaluationContext;
import io.devscope.api.invariant.InvariantEvaluationResult;
import io.devscope.api.invariant.InvariantRegistry;
import io.devscope.api.invariant.ScopeIdentity;
import io.devscope.core.id.IdGenerator;
import io.devscope.core.time.EvidenceClock;
import io.devscope.core.validation.ValidationSupport;
import io.devscope.evidence.model.EvidenceBundle;
import io.devscope.evidence.model.EvidenceValidator;
import io.devscope.invariants.context.BundleEvaluationContext;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Pure, deterministic in-memory invariant evaluation engine.
 * Isolates {@link RuntimeException}s thrown by custom invariants without catching fatal JVM
 * {@link Error}s, and never silently reads the machine wall clock.
 */
public final class InvariantEngine {

    private static final int MAX_SANITIZED_ERROR_LENGTH = 160;

    private final EvaluationEngineConfig config;
    private final EvidenceClock clock;
    private final IdGenerator idGenerator;
    private final EvidenceValidator evidenceValidator;

    public InvariantEngine(
        EvaluationEngineConfig config,
        EvidenceClock clock,
        IdGenerator idGenerator
    ) {
        this.config = Objects.requireNonNull(config, "config must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.idGenerator = Objects.requireNonNull(idGenerator, "idGenerator must not be null");
        this.evidenceValidator = new EvidenceValidator();
    }

    public EngineEvaluationSummary evaluate(
        EvidenceBundle bundle,
        InvariantRegistry registry,
        EnvironmentScope environment
    ) {
        Objects.requireNonNull(bundle, "bundle must not be null");
        Objects.requireNonNull(registry, "registry must not be null");
        Objects.requireNonNull(environment, "environment must not be null");

        evidenceValidator.validateBundle(bundle);
        BundleEvaluationContext context = BundleEvaluationContext.fromBundle(
            bundle,
            clock.now(),
            environment,
            idGenerator
        );

        List<Invariant> snapshot = registry.snapshot();
        List<InvariantEvaluationResult> allResults = new ArrayList<>();
        List<String> slowWarnings = new ArrayList<>();

        for (Invariant invariant : snapshot) {
            long startNanos = clock.monotonicTimeNanos();
            List<InvariantEvaluationResult> singleResults = runIsolated(invariant, context);
            long elapsedNanos = Math.max(0L, clock.monotonicTimeNanos() - startNanos);

            for (InvariantEvaluationResult res : singleResults) {
                allResults.add(res.withDurationNanos(elapsedNanos));
            }
            if (elapsedNanos > config.slowEvaluationWarningThreshold().toNanos()) {
                slowWarnings.add("Invariant '" + invariant.id() + "' (" + invariant.version()
                    + ") exceeded threshold: " + elapsedNanos + " ns");
            }
        }

        return new EngineEvaluationSummary(
            EngineEvaluationSummary.aggregateStatus(allResults),
            allResults,
            slowWarnings
        );
    }

    private List<InvariantEvaluationResult> runIsolated(
        Invariant invariant,
        InvariantEvaluationContext context
    ) {
        try {
            List<InvariantEvaluationResult> results = invariant.evaluate(context);
            if (results == null || results.isEmpty()) {
                return List.of(new InvariantEvaluationResult(
                    context.nextEvaluationId(),
                    invariant.id(),
                    invariant.version(),
                    context.evaluationTime(),
                    ScopeIdentity.bundleScope(EvaluationBoundary.BUNDLE_WINDOW),
                    EvaluationBoundary.BUNDLE_WINDOW,
                    EvaluationStatus.NOT_EVALUATED,
                    EvaluationReasonCode.SCOPE_NOT_APPLICABLE,
                    "Invariant returned no evaluation results",
                    List.of(),
                    List.of(),
                    Set.of(),
                    0L
                ));
            }
            return results;
        } catch (RuntimeException ex) {
            if (config.failOnEvaluatorError()) {
                throw ex;
            }
            return List.of(new InvariantEvaluationResult(
                context.nextEvaluationId(),
                invariant.id(),
                invariant.version(),
                context.evaluationTime(),
                ScopeIdentity.bundleScope(EvaluationBoundary.BUNDLE_WINDOW),
                EvaluationBoundary.BUNDLE_WINDOW,
                EvaluationStatus.NOT_EVALUATED,
                EvaluationReasonCode.EVALUATOR_ERROR,
                sanitizeExceptionSummary(ex),
                List.of(),
                List.of(),
                Set.of(),
                0L
            ));
        }
    }

    private static String sanitizeExceptionSummary(RuntimeException ex) {
        String type = ex.getClass().getSimpleName();
        String msg = ex.getMessage();
        if (msg == null || msg.isBlank() || ValidationSupport.containsAnyControlChars(msg)) {
            return "Evaluator failed with " + type;
        }
        String bounded = msg.length() > MAX_SANITIZED_ERROR_LENGTH
            ? msg.substring(0, MAX_SANITIZED_ERROR_LENGTH) + "..."
            : msg;
        return "Evaluator failed with " + type + ": " + bounded;
    }
}
