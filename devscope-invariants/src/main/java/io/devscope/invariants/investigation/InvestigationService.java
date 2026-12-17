package io.devscope.invariants.investigation;

import io.devscope.core.validation.ValidationSupport;
import io.devscope.evidence.model.EvidenceBundle;
import io.devscope.invariants.diagnostics.DiagnosticProjector;
import io.devscope.invariants.diagnostics.DiagnosticReportRenderer;
import io.devscope.invariants.engine.EngineEvaluationSummary;
import io.devscope.invariants.engine.InvariantEngine;
import io.devscope.api.invariant.InvariantRegistry;

import java.io.IOException;
import java.util.Objects;

/**
 * Read-only orchestration of replay, invariant evaluation, projection and report rendering.
 * The caller owns the evidence source and all evaluator registrations.
 */
public final class InvestigationService {
    private final InvestigationEvidenceSource evidenceSource;
    private final InvariantRegistry invariantRegistry;
    private final InvariantEngine invariantEngine;
    private final DiagnosticProjector projector;
    private final DiagnosticReportRenderer renderer;

    public InvestigationService(
        InvestigationEvidenceSource evidenceSource,
        InvariantRegistry invariantRegistry,
        InvariantEngine invariantEngine
    ) {
        this(evidenceSource, invariantRegistry, invariantEngine,
            new DiagnosticProjector(), new DiagnosticReportRenderer());
    }

    public InvestigationService(
        InvestigationEvidenceSource evidenceSource,
        InvariantRegistry invariantRegistry,
        InvariantEngine invariantEngine,
        DiagnosticProjector projector,
        DiagnosticReportRenderer renderer
    ) {
        this.evidenceSource = Objects.requireNonNull(evidenceSource, "evidenceSource must not be null");
        this.invariantRegistry = Objects.requireNonNull(invariantRegistry, "invariantRegistry must not be null");
        this.invariantEngine = Objects.requireNonNull(invariantEngine, "invariantEngine must not be null");
        this.projector = Objects.requireNonNull(projector, "projector must not be null");
        this.renderer = Objects.requireNonNull(renderer, "renderer must not be null");
    }

    public InvestigationResult investigate(InvestigationRequest request) {
        Objects.requireNonNull(request, "request must not be null");
        final InvestigationEvidenceSource.Replay replay;
        try {
            replay = Objects.requireNonNull(
                evidenceSource.replay(request.bundleId()),
                "evidenceSource returned null replay"
            );
        } catch (IOException | RuntimeException ex) {
            return failed(ex);
        }

        if (replay.bundle().isEmpty()) {
            return new InvestigationResult(
                InvestigationResult.Outcome.NOT_FOUND,
                null, null, null, null, replay.recoveryWarnings(), null
            );
        }

        try {
            EvidenceBundle bundle = replay.bundle().get();
            EngineEvaluationSummary evaluation = invariantEngine.evaluate(
                bundle, invariantRegistry, request.environment()
            );
            DiagnosticProjector.Projection projection = projector.project(bundle, evaluation.results());
            String report = renderer.render(projection, bundle);
            return new InvestigationResult(
                InvestigationResult.Outcome.FOUND,
                java.util.Optional.of(evaluation),
                java.util.Optional.of(projection),
                java.util.Optional.of(report),
                java.util.Optional.of(bundle.completeness()),
                replay.recoveryWarnings(),
                null
            );
        } catch (RuntimeException ex) {
            return failed(ex, replay.recoveryWarnings());
        }
    }

    private static InvestigationResult failed(Exception ex) {
        return failed(ex, java.util.List.of());
    }

    private static InvestigationResult failed(Exception ex, java.util.List<String> warnings) {
        String message = ex.getMessage();
        String safe = message == null || message.isBlank() || ValidationSupport.containsAnyControlChars(message)
            ? ex.getClass().getSimpleName()
            : message;
        if (safe.length() > 160) {
            safe = safe.substring(0, 160) + "...";
        }
        return new InvestigationResult(
            InvestigationResult.Outcome.FAILED,
            null, null, null, null, warnings,
            java.util.Optional.of(safe)
        );
    }
}
