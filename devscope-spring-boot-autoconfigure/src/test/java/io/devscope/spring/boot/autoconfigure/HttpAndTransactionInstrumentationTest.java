package io.devscope.spring.boot.autoconfigure;

import io.devscope.api.capture.DevScopeClient;
import io.devscope.api.evidence.EventType;
import io.devscope.api.evidence.Outcome;
import io.devscope.evidence.model.EvidenceEvent;
import io.devscope.spring.boot.autoconfigure.capture.AsyncBatchingEvidenceCollector;
import io.devscope.spring.boot.autoconfigure.config.DevScopeAutoConfiguration;
import io.devscope.spring.boot.autoconfigure.config.DevScopeTransactionAutoConfiguration;
import io.devscope.spring.boot.autoconfigure.config.DevScopeWebAutoConfiguration;
import io.devscope.spring.boot.autoconfigure.context.ExecutionScopeHolder;
import io.devscope.spring.boot.autoconfigure.http.DevScopeHttpServerFilter;
import io.devscope.storage.bundle.LocalEvidenceStore;
import io.devscope.storage.query.EvidenceQuery;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.WebApplicationContext;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(
    classes = HttpAndTransactionInstrumentationTest.TestApp.class,
    properties = {
        "devscope.enabled=true",
        "devscope.service.name=orders-api"
    }
)
class HttpAndTransactionInstrumentationTest {

    @TempDir
    static Path tempDir;

    @DynamicPropertySource
    static void registerProps(DynamicPropertyRegistry registry) {
        registry.add("devscope.storage.directory", () -> tempDir.toString());
    }

    @Autowired
    WebApplicationContext wac;

    @Autowired
    DevScopeHttpServerFilter httpFilter;

    @Autowired
    TestTxManager txManager;

    @Autowired
    DevScopeClient client;

    @Autowired
    AsyncBatchingEvidenceCollector collector;

    @Autowired
    LocalEvidenceStore store;

    @Test
    void httpFilterExtractsTraceparentAndCorrelationWithoutCapturingBodiesOrSecrets() throws Exception {
        MockMvc mockMvc = MockMvcBuilders.webAppContextSetup(wac)
            .addFilters(httpFilter)
            .build();

        String traceId = "0123456789abcdef0123456789abcdef";
        String parentSpan = "1111222233334444";

        mockMvc.perform(post("/orders")
                .header("traceparent", "00-" + traceId + "-" + parentSpan + "-01")
                .header("X-Correlation-Id", "corr-http-1")
                .header("Authorization", "Bearer super-secret-jwt")
                .header("Cookie", "SESSION=secret-cookie")
                .content("{\"secretPayload\":\"do-not-capture\"}"))
            .andExpect(status().isOk());

        assertThat(ExecutionScopeHolder.isEmpty()).isTrue();

        // Malformed traceparent must NOT fabricate traceId
        mockMvc.perform(post("/orders")
                .header("traceparent", "invalid-traceparent"))
            .andExpect(status().isOk());

        collector.flushNow();
        store.flushAndSync();

        List<EvidenceEvent> httpEvents = store.query(
            EvidenceQuery.builder().eventType(EventType.HTTP_SERVER).limit(20).build()
        ).events();

        assertThat(httpEvents).hasSizeGreaterThanOrEqualTo(2);
        EvidenceEvent traced = httpEvents.stream()
            .filter(e -> e.execution().traceId().map(traceId::equals).orElse(false))
            .findFirst()
            .orElseThrow();
        assertThat(traced.execution().parentSpanId()).contains(parentSpan);
        assertThat(traced.execution().spanId()).isPresent();
        assertThat(traced.execution().correlationId()).contains("corr-http-1");
        assertThat(traced.operation().outcome()).isEqualTo(Outcome.SUCCESS);
        assertThat(traced.attributes().toString())
            .doesNotContain("super-secret-jwt")
            .doesNotContain("secret-cookie")
            .doesNotContain("do-not-capture");

        EvidenceEvent untraced = httpEvents.stream()
            .filter(e -> e.execution().traceId().isEmpty())
            .findFirst()
            .orElseThrow();
        assertThat(untraced.execution().traceId()).isEmpty();
    }

    @Test
    void transactionListenerHandlesRequiredRequiresNewRollbackAndCommitFailure() throws Exception {
        TransactionTemplate required = new TransactionTemplate(txManager);
        TransactionTemplate requiresNew = new TransactionTemplate(txManager);
        requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

        // 1. Outer REQUIRED + inner REQUIRED (must share txId) + nested REQUIRES_NEW (must get distinct txId)
        required.executeWithoutResult(outerStatus -> {
            client.stateChange().entityType("order").entityId("o-outer").previousState("A").newState("B").record();
            required.executeWithoutResult(innerStatus ->
                client.stateChange().entityType("order").entityId("o-inner").previousState("B").newState("C").record()
            );
            requiresNew.executeWithoutResult(newStatus ->
                client.stateChange().entityType("audit").entityId("a-1").previousState("X").newState("Y").record()
            );
        });

        // 2. Rollback
        required.executeWithoutResult(status -> {
            client.stateChange().entityType("order").entityId("o-rb").previousState("A").newState("B").record();
            status.setRollbackOnly();
        });

        // 3. Commit failure with TransactionSystemException -> STATUS_UNKNOWN -> Outcome.UNKNOWN
        txManager.nextCommitFailure = new org.springframework.transaction.TransactionSystemException("Simulated commit failure");
        assertThatThrownBy(() -> required.executeWithoutResult(status ->
            client.stateChange().entityType("order").entityId("o-unk").previousState("A").newState("B").record()
        )).isInstanceOf(TransactionException.class);

        // 4. Rollback failure -> afterRollback(failure) -> TRANSACTION_ROLLBACK + Outcome.FAILURE
        txManager.nextRollbackFailure = new IllegalStateException("Simulated rollback failure");
        assertThatThrownBy(() -> required.executeWithoutResult(status -> {
            client.stateChange().entityType("order").entityId("o-fail").previousState("A").newState("B").record();
            status.setRollbackOnly();
        })).isInstanceOf(IllegalStateException.class);

        collector.flushNow();
        store.flushAndSync();

        List<EvidenceEvent> all = store.query(EvidenceQuery.builder().limit(100).build()).events();
        List<EvidenceEvent> states = all.stream().filter(e -> e.eventType() == EventType.DOMAIN_STATE_CHANGE).toList();

        String outerTxId = states.stream().filter(e -> e.execution().entityId().map("o-outer"::equals).orElse(false))
            .findFirst().orElseThrow().execution().transactionId().orElseThrow();
        String innerTxId = states.stream().filter(e -> e.execution().entityId().map("o-inner"::equals).orElse(false))
            .findFirst().orElseThrow().execution().transactionId().orElseThrow();
        String newTxId = states.stream().filter(e -> e.execution().entityId().map("a-1"::equals).orElse(false))
            .findFirst().orElseThrow().execution().transactionId().orElseThrow();
        String rbTxId = states.stream().filter(e -> e.execution().entityId().map("o-rb"::equals).orElse(false))
            .findFirst().orElseThrow().execution().transactionId().orElseThrow();
        String unkTxId = states.stream().filter(e -> e.execution().entityId().map("o-unk"::equals).orElse(false))
            .findFirst().orElseThrow().execution().transactionId().orElseThrow();
        String failTxId = states.stream().filter(e -> e.execution().entityId().map("o-fail"::equals).orElse(false))
            .findFirst().orElseThrow().execution().transactionId().orElseThrow();

        // REQUIRED shares identity; REQUIRES_NEW gets distinct identity
        assertThat(innerTxId).isEqualTo(outerTxId);
        assertThat(newTxId).isNotEqualTo(outerTxId);

        // Exactly 1 begin and 1 terminal event per physical transaction
        assertThat(all.stream().filter(e -> e.eventType() == EventType.TRANSACTION_BEGIN
            && e.execution().transactionId().map(outerTxId::equals).orElse(false))).hasSize(1);
        assertThat(all.stream().filter(e -> e.eventType() == EventType.TRANSACTION_COMMIT
            && e.execution().transactionId().map(outerTxId::equals).orElse(false)
            && e.operation().outcome() == Outcome.SUCCESS)).hasSize(1);

        assertThat(all.stream().filter(e -> e.eventType() == EventType.TRANSACTION_ROLLBACK
            && e.execution().transactionId().map(rbTxId::equals).orElse(false)
            && e.operation().outcome() == Outcome.SUCCESS)).hasSize(1);

        assertThat(all.stream().filter(e -> e.eventType() == EventType.TRANSACTION_COMMIT
            && e.execution().transactionId().map(unkTxId::equals).orElse(false)
            && e.operation().outcome() == Outcome.UNKNOWN)).hasSize(1);

        assertThat(all.stream().filter(e -> e.eventType() == EventType.TRANSACTION_ROLLBACK
            && e.execution().transactionId().map(failTxId::equals).orElse(false)
            && e.operation().outcome() == Outcome.FAILURE)).hasSize(1);
    }

    @Configuration
    @ImportAutoConfiguration({
        DevScopeAutoConfiguration.class,
        DevScopeWebAutoConfiguration.class,
        DevScopeTransactionAutoConfiguration.class
    })
    static class TestApp {
        @Bean
        TestTxManager txManager() {
            return new TestTxManager();
        }

        @RestController
        static class OrdersController {
            private final DevScopeClient client;

            OrdersController(DevScopeClient client) {
                this.client = client;
            }

            @PostMapping("/orders")
            String create(@RequestBody(required = false) String body) {
                client.operation("OrdersController.create").outcome(Outcome.SUCCESS).record();
                return "ok";
            }
        }
    }

    static class TestTxManager extends AbstractPlatformTransactionManager {
        volatile RuntimeException nextCommitFailure;
        volatile RuntimeException nextRollbackFailure;

        @Override
        protected Object doGetTransaction() {
            TxHandle existing = (TxHandle) TransactionSynchronizationManager.getResource(this);
            return existing != null ? existing : new TxHandle();
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {
            ((TxHandle) transaction).active = true;
            TransactionSynchronizationManager.bindResource(this, transaction);
        }

        @Override
        protected Object doSuspend(Object transaction) {
            TransactionSynchronizationManager.unbindResourceIfPossible(this);
            return transaction;
        }

        @Override
        protected void doResume(Object transaction, Object suspendedResources) {
            TransactionSynchronizationManager.bindResource(this, suspendedResources);
        }

        @Override
        protected boolean isExistingTransaction(Object transaction) {
            return ((TxHandle) transaction).active;
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
            RuntimeException failure = nextCommitFailure;
            nextCommitFailure = null;
            if (failure != null) {
                throw failure;
            }
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) {
            RuntimeException failure = nextRollbackFailure;
            nextRollbackFailure = null;
            if (failure != null) {
                throw failure;
            }
        }

        @Override
        protected void doCleanupAfterCompletion(Object transaction) {
            ((TxHandle) transaction).active = false;
            TransactionSynchronizationManager.unbindResourceIfPossible(this);
        }

        private static class TxHandle {
            boolean active;
        }
    }
}
