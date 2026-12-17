package io.devscope.spring.boot.autoconfigure.tx;

import io.devscope.api.evidence.EventType;
import io.devscope.api.evidence.OperationKind;
import io.devscope.api.evidence.Outcome;
import io.devscope.core.id.IdGenerator;
import io.devscope.evidence.model.AttributeValue;
import io.devscope.spring.boot.autoconfigure.capture.DefaultDevScopeClient;
import io.devscope.spring.boot.autoconfigure.config.DevScopeProperties;
import io.devscope.spring.boot.autoconfigure.context.ExecutionScopeHolder;
import io.devscope.spring.boot.autoconfigure.context.TxScope;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.TransactionExecution;
import org.springframework.transaction.TransactionExecutionListener;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/**
 * Observes Spring physical transaction lifecycles via {@link TransactionExecutionListener}
 * (plus {@link TransactionSynchronization#afterCompletion} for {@code STATUS_UNKNOWN}),
 * guaranteeing exactly one begin and one terminal event per physical transaction.
 * {@code REQUIRED} participants share the active {@code transactionId}; {@code REQUIRES_NEW}
 * receives a distinct {@code transactionId}.
 */
public final class DevScopeTransactionExecutionListener implements TransactionExecutionListener {

    private final DefaultDevScopeClient client;
    private final DevScopeProperties properties;
    private final IdGenerator idGenerator;

    public DevScopeTransactionExecutionListener(
        DefaultDevScopeClient client,
        DevScopeProperties properties,
        IdGenerator idGenerator
    ) {
        this.client = client;
        this.properties = properties;
        this.idGenerator = idGenerator;
    }

    @Override
    public void afterBegin(TransactionExecution transaction, Throwable beginFailure) {
        if (!transaction.hasTransaction() || !transaction.isNewTransaction()) {
            return;
        }
        try {
            TxScope txScope = new TxScope(idGenerator.newEventId());
            ExecutionScopeHolder.pushTransaction(txScope);

            if (beginFailure == null && TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.registerSynchronization(new UnknownOutcomeSync(txScope));
            }

            Outcome outcome = beginFailure == null ? Outcome.SUCCESS : Outcome.FAILURE;
            Map<String, AttributeValue> attrs = baseAttrs(transaction, beginFailure);
            emitTxEvent(EventType.TRANSACTION_BEGIN, "tx.begin", outcome, attrs);

            if (beginFailure != null) {
                txScope.markTerminalEmitted();
                ExecutionScopeHolder.popTransaction();
            }
        } catch (RuntimeException ex) {
            if (properties.isStrictTestMode()) {
                throw ex;
            }
        }
    }

    @Override
    public void afterCommit(TransactionExecution transaction, Throwable commitFailure) {
        if (!transaction.hasTransaction() || !transaction.isNewTransaction()) {
            return;
        }
        try {
            Optional<TxScope> activeOpt = ExecutionScopeHolder.currentTransaction();
            if (activeOpt.isEmpty()) {
                return;
            }
            TxScope txScope = activeOpt.get();
            if (txScope.markTerminalEmitted()) {
                Outcome outcome;
                if (commitFailure == null) {
                    outcome = txScope.isUnknownCompletion() ? Outcome.UNKNOWN : Outcome.SUCCESS;
                } else if (txScope.isUnknownCompletion() && commitFailure instanceof TransactionException) {
                    outcome = Outcome.UNKNOWN;
                } else {
                    outcome = Outcome.FAILURE;
                }
                Map<String, AttributeValue> attrs = baseAttrs(transaction, commitFailure);
                emitTxEvent(EventType.TRANSACTION_COMMIT, "tx.commit", outcome, attrs);
            }
        } catch (RuntimeException ex) {
            if (properties.isStrictTestMode()) {
                throw ex;
            }
        } finally {
            ExecutionScopeHolder.popTransaction();
        }
    }

    @Override
    public void afterRollback(TransactionExecution transaction, Throwable rollbackFailure) {
        if (!transaction.hasTransaction() || !transaction.isNewTransaction()) {
            return;
        }
        try {
            Optional<TxScope> activeOpt = ExecutionScopeHolder.currentTransaction();
            if (activeOpt.isEmpty()) {
                return;
            }
            TxScope txScope = activeOpt.get();
            if (txScope.markTerminalEmitted()) {
                Outcome outcome;
                if (rollbackFailure != null) {
                    outcome = Outcome.FAILURE;
                } else {
                    outcome = txScope.isUnknownCompletion() ? Outcome.UNKNOWN : Outcome.SUCCESS;
                }
                Map<String, AttributeValue> attrs = baseAttrs(transaction, rollbackFailure);
                emitTxEvent(EventType.TRANSACTION_ROLLBACK, "tx.rollback", outcome, attrs);
            }
        } catch (RuntimeException ex) {
            if (properties.isStrictTestMode()) {
                throw ex;
            }
        } finally {
            ExecutionScopeHolder.popTransaction();
        }
    }

    private void emitTxEvent(
        EventType eventType,
        String opName,
        Outcome outcome,
        Map<String, AttributeValue> attrs
    ) {
        client.emitRawEvent(
            eventType,
            opName,
            OperationKind.INTERNAL,
            outcome,
            null,
            null,
            attrs,
            List.of(),
            Set.of()
        );
    }

    private static Map<String, AttributeValue> baseAttrs(TransactionExecution tx, Throwable failure) {
        Map<String, AttributeValue> attrs = new TreeMap<>();
        if (failure != null) {
            attrs.put("exception.type", AttributeValue.ofString(failure.getClass().getName()));
        }
        if (tx.isReadOnly()) {
            attrs.put("tx.readOnly", AttributeValue.ofBoolean(true));
        }
        return attrs;
    }

    private final class UnknownOutcomeSync implements TransactionSynchronization {
        private final TxScope txScope;

        private UnknownOutcomeSync(TxScope txScope) {
            this.txScope = txScope;
        }

        @Override
        public void afterCompletion(int status) {
            if (status == STATUS_UNKNOWN) {
                txScope.markUnknownCompletion();
            }
        }
    }
}
