package io.devscope.spring.boot.autoconfigure.async;

import io.devscope.api.evidence.EventType;
import io.devscope.api.evidence.OperationKind;
import io.devscope.api.evidence.Outcome;
import io.devscope.evidence.model.AttributeValue;
import io.devscope.evidence.model.EvidenceRelationship;
import io.devscope.api.evidence.RelationshipType;
import io.devscope.spring.boot.autoconfigure.capture.DefaultDevScopeClient;
import io.devscope.spring.boot.autoconfigure.context.ExecutionScopeHolder;
import org.springframework.core.task.TaskDecorator;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.Set;

/**
 * Propagates the caller's {@link io.devscope.spring.boot.autoconfigure.context.ExecutionScope}
 * (excluding thread-bound transaction scopes) to Spring async/executor worker threads.
 */
public final class DevScopeTaskDecorator implements TaskDecorator {

    private final DefaultDevScopeClient client;

    /** Compatibility constructor for direct use when capture is not configured. */
    public DevScopeTaskDecorator() {
        this(null);
    }

    public DevScopeTaskDecorator(DefaultDevScopeClient client) {
        this.client = client;
    }

    @Override
    public Runnable decorate(Runnable runnable) {
        if (client == null) {
            return ExecutionScopeHolder.wrap(runnable);
        }

        boolean transactionPresentAtSubmission = ExecutionScopeHolder.currentTransaction().isPresent();
        String handoffId = UUID.randomUUID().toString().replace("-", "");
        Map<String, AttributeValue> submitAttributes = lifecycleAttributes(
            "SUBMIT", handoffId, transactionPresentAtSubmission
        );
        Optional<String> submissionEventId = safeEmit(
            EventType.SERVICE_OPERATION,
            "async.submit",
            Outcome.UNKNOWN,
            submitAttributes,
            List.of()
        );

        Runnable lifecycle = () -> {
            Map<String, AttributeValue> startAttributes = lifecycleAttributes(
                "RUN", handoffId, transactionPresentAtSubmission
            );
            List<EvidenceRelationship> causalLink = submissionEventId
                .map(id -> List.of(new EvidenceRelationship(
                    id,
                    RelationshipType.ASYNC_FOLLOWS_FROM,
                    Optional.empty(),
                    Optional.of(handoffId)
                )))
                .orElseGet(List::of);
            safeEmit(EventType.SERVICE_OPERATION, "async.run", Outcome.UNKNOWN, startAttributes, causalLink);

            Throwable failure = null;
            try {
                runnable.run();
            } catch (RuntimeException | Error ex) {
                failure = ex;
                throw ex;
            } finally {
                Map<String, AttributeValue> completionAttributes = lifecycleAttributes(
                    "COMPLETE", handoffId, transactionPresentAtSubmission
                );
                safeEmit(
                    EventType.SERVICE_OPERATION,
                    "async.complete",
                    failure == null ? Outcome.SUCCESS : Outcome.FAILURE,
                    completionAttributes,
                    causalLink
                );
            }
        };
        return ExecutionScopeHolder.wrap(lifecycle);
    }

    private static Map<String, AttributeValue> lifecycleAttributes(
        String phase,
        String handoffId,
        boolean transactionPresentAtSubmission
    ) {
        return Map.of(
            "async.phase", AttributeValue.ofEnum(phase),
            "async.handoff.id", AttributeValue.ofString(handoffId),
            "async.transaction.context", AttributeValue.ofEnum(
                transactionPresentAtSubmission ? "NOT_PROPAGATED" : "NOT_PRESENT"
            )
        );
    }

    private Optional<String> safeEmit(
        EventType eventType,
        String operationName,
        Outcome outcome,
        Map<String, AttributeValue> attributes,
        List<EvidenceRelationship> relationships
    ) {
        try {
            return client.emitRawEventReturningId(
                eventType,
                operationName,
                OperationKind.INTERNAL,
                outcome,
                null,
                null,
                attributes,
                relationships,
                Set.of()
            );
        } catch (RuntimeException ignored) {
            // Capture must remain fail-open and must not alter task behavior.
            return Optional.empty();
        }
    }
}
