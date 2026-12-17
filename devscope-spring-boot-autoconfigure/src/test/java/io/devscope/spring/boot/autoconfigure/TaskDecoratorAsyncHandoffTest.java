package io.devscope.spring.boot.autoconfigure;

import io.devscope.core.id.UuidIdGenerator;
import io.devscope.core.privacy.AttributeAllowlist;
import io.devscope.core.privacy.DefaultRedactionPolicy;
import io.devscope.core.time.SystemEvidenceClock;
import io.devscope.evidence.model.EvidenceEvent;
import io.devscope.spring.boot.autoconfigure.async.DevScopeTaskDecorator;
import io.devscope.spring.boot.autoconfigure.capture.AsyncBatchingEvidenceCollector;
import io.devscope.spring.boot.autoconfigure.capture.CollectorHealthMetrics;
import io.devscope.spring.boot.autoconfigure.capture.DefaultDevScopeClient;
import io.devscope.spring.boot.autoconfigure.config.DevScopeProperties;
import io.devscope.spring.boot.autoconfigure.context.ExecutionScope;
import io.devscope.spring.boot.autoconfigure.context.ExecutionScopeHolder;
import io.devscope.spring.boot.autoconfigure.context.TxScope;
import io.devscope.storage.bundle.LocalEvidenceStore;
import io.devscope.storage.config.StorageConfig;
import io.devscope.storage.query.EvidenceQuery;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TaskDecoratorAsyncHandoffTest {

    @Test
    void capturesSubmitRunAndFailureCompletionWithoutChangingTaskException(@TempDir Path dir) throws Exception {
        SystemEvidenceClock clock = new SystemEvidenceClock();
        DevScopeProperties properties = new DevScopeProperties();
        properties.setEnabled(true);
        try (LocalEvidenceStore store = LocalEvidenceStore.open(StorageConfig.builder(dir).build(), clock)) {
            CollectorHealthMetrics metrics = new CollectorHealthMetrics();
            AsyncBatchingEvidenceCollector collector = new AsyncBatchingEvidenceCollector(
                32, 16, Duration.ofMillis(10), Duration.ofSeconds(1),
                store, clock, new UuidIdGenerator(), metrics
            );
            DefaultDevScopeClient client = new DefaultDevScopeClient(
                properties,
                collector,
                new DefaultRedactionPolicy(
                    new AttributeAllowlist(properties.getPrivacy().getAllowlistedAttributes()),
                    java.util.Set.of(), null, 128
                ),
                null,
                clock,
                new UuidIdGenerator(),
                "test-instance"
            );
            collector.start();
            try {
                ExecutionScopeHolder.pushScope(new ExecutionScope(
                    Optional.of("0123456789abcdef0123456789abcdef"),
                    Optional.of("0123456789abcdef"),
                    Optional.empty(),
                    Optional.of("corr-1"),
                    Optional.empty()
                ));
                Runnable decorated = new DevScopeTaskDecorator(client).decorate(() -> {
                    throw new IllegalStateException("task-failure");
                });
                ExecutionScopeHolder.popScope();

                assertThatThrownBy(decorated::run)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("task-failure");
                assertThat(ExecutionScopeHolder.isEmpty()).isTrue();

                collector.flushNow();
                store.flushAndSync();
                List<EvidenceEvent> events = store.query(EvidenceQuery.builder().limit(20).build()).events();
                assertThat(events).extracting(e -> e.operation().name())
                    .containsExactlyInAnyOrder("async.submit", "async.run", "async.complete");
                EvidenceEvent run = events.stream()
                    .filter(e -> e.operation().name().equals("async.run"))
                    .findFirst().orElseThrow();
                EvidenceEvent submit = events.stream()
                    .filter(e -> e.operation().name().equals("async.submit"))
                    .findFirst().orElseThrow();
                EvidenceEvent complete = events.stream()
                    .filter(e -> e.operation().name().equals("async.complete"))
                    .findFirst().orElseThrow();
                assertThat(run.relationships()).anySatisfy(rel -> {
                    assertThat(rel.targetEventId()).isEqualTo(submit.eventId());
                    assertThat(rel.type().name()).isEqualTo("ASYNC_FOLLOWS_FROM");
                });
                assertThat(complete.operation().outcome().name()).isEqualTo("FAILURE");
                assertThat(run.execution().traceId()).contains("0123456789abcdef0123456789abcdef");
                assertThat(run.execution().correlationId()).contains("corr-1");
                assertThat(run.execution().transactionId()).isEmpty();
                assertThat(run.attributes().get("async.transaction.context").toString())
                    .contains("NOT_PRESENT");
            } finally {
                collector.stop();
            }
        } finally {
            ExecutionScopeHolder.clearAll();
        }
    }

    @Test
    void reusedExecutorThreadDoesNotRetainScope(@TempDir Path dir) throws Exception {
        SystemEvidenceClock clock = new SystemEvidenceClock();
        DevScopeProperties properties = new DevScopeProperties();
        properties.setEnabled(true);
        try (LocalEvidenceStore store = LocalEvidenceStore.open(StorageConfig.builder(dir).build(), clock)) {
            AsyncBatchingEvidenceCollector collector = new AsyncBatchingEvidenceCollector(
                16, 8, Duration.ofMillis(10), Duration.ofSeconds(1), store, clock,
                new UuidIdGenerator(), new CollectorHealthMetrics()
            );
            DefaultDevScopeClient client = new DefaultDevScopeClient(
                properties, collector,
                new DefaultRedactionPolicy(
                    new AttributeAllowlist(properties.getPrivacy().getAllowlistedAttributes()),
                    java.util.Set.of(), null, 128
                ), null, clock, new UuidIdGenerator(), "test-instance"
            );
            collector.start();
            try {
                AtomicReference<Boolean> emptyAfterRun = new AtomicReference<>(false);
                ExecutionScopeHolder.pushScope(new ExecutionScope(
                    Optional.empty(), Optional.empty(), Optional.empty(), Optional.of("corr-2"), Optional.empty()
                ));
                Runnable decorated = new DevScopeTaskDecorator(client).decorate(() ->
                    emptyAfterRun.set(false)
                );
                ExecutionScopeHolder.popScope();
                decorated.run();
                emptyAfterRun.set(ExecutionScopeHolder.isEmpty());
                assertThat(emptyAfterRun.get()).isTrue();
            } finally {
                collector.stop();
            }
        } finally {
            ExecutionScopeHolder.clearAll();
        }
    }

    @Test
    void taskDecoratorDoesNotPropagateThreadBoundTransactionScope() throws Exception {
        AtomicBoolean childHasNoTransaction = new AtomicBoolean(false);
        ExecutionScopeHolder.pushTransaction(new TxScope("tx-parent"));
        try {
            Runnable decorated = new DevScopeTaskDecorator().decorate(
                () -> childHasNoTransaction.set(ExecutionScopeHolder.currentTransaction().isEmpty())
            );
            Thread child = new Thread(decorated, "test-async-child");
            child.start();
            child.join();
        } finally {
            ExecutionScopeHolder.popTransaction();
            ExecutionScopeHolder.clearAll();
        }
        assertThat(childHasNoTransaction.get()).isTrue();
    }
}
