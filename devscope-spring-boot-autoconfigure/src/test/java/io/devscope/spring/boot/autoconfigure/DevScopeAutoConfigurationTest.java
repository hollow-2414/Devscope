package io.devscope.spring.boot.autoconfigure;

import io.devscope.api.capture.DevScopeClient;
import io.devscope.core.id.IdGenerator;
import io.devscope.core.privacy.AttributeAllowlist;
import io.devscope.core.privacy.DefaultRedactionPolicy;
import io.devscope.core.time.FixedEvidenceClock;
import io.devscope.evidence.model.EvidenceEvent;
import io.devscope.spring.boot.autoconfigure.capture.AsyncBatchingEvidenceCollector;
import io.devscope.spring.boot.autoconfigure.capture.CollectorHealthMetrics;
import io.devscope.spring.boot.autoconfigure.config.DevScopeAutoConfiguration;
import io.devscope.spring.boot.autoconfigure.config.DevScopeJdbcAutoConfiguration;
import io.devscope.spring.boot.autoconfigure.config.DevScopeKafkaAutoConfiguration;
import io.devscope.spring.boot.autoconfigure.jdbc.DevScopeJdbcDataSourcePostProcessor;
import io.devscope.spring.boot.autoconfigure.kafka.DevScopeKafkaBeanPostProcessor;
import io.devscope.spring.boot.autoconfigure.context.ExecutionScope;
import io.devscope.spring.boot.autoconfigure.context.ExecutionScopeHolder;
import io.devscope.storage.bundle.LocalEvidenceStore;
import io.devscope.storage.query.EvidenceQuery;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.h2.jdbcx.JdbcDataSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import javax.sql.DataSource;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class DevScopeAutoConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(DevScopeAutoConfiguration.class, DevScopeJdbcAutoConfiguration.class,
            DevScopeKafkaAutoConfiguration.class));

    @TempDir
    Path tempDir;

    @Test
    void disabledByDefaultRegistersNoOpClientAndNoStorageOrCollectorBeans() {
        contextRunner.run(ctx -> {
            assertThat(ctx).hasSingleBean(DevScopeClient.class);
            assertThat(ctx.getBean(DevScopeClient.class).isEnabled()).isFalse();
            assertThat(ctx).doesNotHaveBean(LocalEvidenceStore.class);
            assertThat(ctx).doesNotHaveBean(AsyncBatchingEvidenceCollector.class);
            assertThat(ctx).doesNotHaveBean(DevScopeJdbcDataSourcePostProcessor.class);
            assertThat(ctx).doesNotHaveBean(DevScopeKafkaBeanPostProcessor.class);
        });

        contextRunner
            .withPropertyValues("devscope.enabled=true", "devscope.mode=DISABLED")
            .run(ctx -> {
                assertThat(ctx.getBean(DevScopeClient.class).isEnabled()).isFalse();
                assertThat(ctx).doesNotHaveBean(LocalEvidenceStore.class);
            });
    }

    @Test
    void enabledWiresCollectorAndStoreAndSupportsCustomOverrides() {
        contextRunner
            .withPropertyValues(
                "devscope.enabled=true",
                "devscope.service.name=orders-svc",
                "devscope.storage.directory=" + tempDir.toString().replace("\\", "/")
            )
            .withBean(FixedEvidenceClock.class, () -> new FixedEvidenceClock(Instant.parse("2026-12-09T10:00:00Z")))
            .run(ctx -> {
                assertThat(ctx).hasSingleBean(DevScopeClient.class);
                assertThat(ctx).hasSingleBean(LocalEvidenceStore.class);
                assertThat(ctx).hasSingleBean(AsyncBatchingEvidenceCollector.class);
                DevScopeClient client = ctx.getBean(DevScopeClient.class);
                assertThat(client.isEnabled()).isTrue();

                client.stateChange()
                    .entityType("order")
                    .entityId("ord-1")
                    .previousState("NEW")
                    .newState("CONFIRMED")
                    .operation("OrderService.confirm")
                    .record();

                AsyncBatchingEvidenceCollector collector = ctx.getBean(AsyncBatchingEvidenceCollector.class);
                collector.flushNow();
                LocalEvidenceStore store = ctx.getBean(LocalEvidenceStore.class);
                store.flushAndSync();

                assertThat(store.query(EvidenceQuery.builder().limit(10).build()).events())
                    .hasSize(1)
                    .first()
                    .satisfies(e -> assertThat(e.service().name()).isEqualTo("orders-svc"));
            });
    }

    @Test
    void missingHmacKeyNeverStoresRawTokenizedEntityId() {
        contextRunner
            .withPropertyValues(
                "devscope.enabled=true",
                "devscope.privacy.tokenize-entity-id=true",
                "devscope.storage.directory=" + tempDir.toString().replace("\\", "/")
            )
            .run(ctx -> {
                DevScopeClient client = ctx.getBean(DevScopeClient.class);
                client.stateChange()
                    .entityType("account")
                    .entityId("raw-secret-acct-99")
                    .previousState("A")
                    .newState("B")
                    .operation("Acct.update")
                    .record();

                ctx.getBean(AsyncBatchingEvidenceCollector.class).flushNow();
                LocalEvidenceStore store = ctx.getBean(LocalEvidenceStore.class);
                store.flushAndSync();

                EvidenceEvent stored = store.query(EvidenceQuery.builder().limit(10).build()).events().get(0);
                assertThat(stored.execution().entityId()).isEmpty();
                assertThat(stored.missingFields()).contains("execution.entityId");
            });
    }

    @Test
    void executionScopeRestoresOnExceptionAndCollectorOverflowNeverThrows() throws Exception {
        ExecutionScopeHolder.pushScope(new ExecutionScope(
            java.util.Optional.empty(), java.util.Optional.empty(),
            java.util.Optional.empty(), java.util.Optional.of("corr-1"), java.util.Optional.empty()
        ));
        Runnable wrapped = ExecutionScopeHolder.wrap((Runnable) () -> {
            throw new IllegalStateException("boom");
        });
        ExecutionScopeHolder.popScope();

        try {
            wrapped.run();
        } catch (IllegalStateException ignored) {
        }
        assertThat(ExecutionScopeHolder.isEmpty()).isTrue();

        // Queue overflow never propagates to business caller
        Instant now = Instant.parse("2026-12-09T10:00:00Z");
        io.devscope.storage.config.StorageConfig sCfg = io.devscope.storage.config.StorageConfig.builder(tempDir).build();
        try (LocalEvidenceStore store = LocalEvidenceStore.open(sCfg, new FixedEvidenceClock(now))) {
            CollectorHealthMetrics metrics = new CollectorHealthMetrics();
            AtomicInteger seq = new AtomicInteger(1);
            AsyncBatchingEvidenceCollector tinyCollector = new AsyncBatchingEvidenceCollector(
                1, 1, Duration.ofMillis(200), Duration.ofMillis(200),
                store, new FixedEvidenceClock(now), () -> "id-" + seq.getAndIncrement(), metrics
            );
            // Not started -> queue/accepting false -> drops without throwing
            io.devscope.spring.boot.autoconfigure.config.DevScopeProperties props =
                new io.devscope.spring.boot.autoconfigure.config.DevScopeProperties();
            props.setEnabled(true);
            io.devscope.spring.boot.autoconfigure.capture.DefaultDevScopeClient client =
                new io.devscope.spring.boot.autoconfigure.capture.DefaultDevScopeClient(
                    props,
                    tinyCollector,
                    new DefaultRedactionPolicy(new AttributeAllowlist(Set.of("previousState", "newState")), Set.of(), null, 128),
                    null,
                    new FixedEvidenceClock(now),
                    () -> "id-" + System.nanoTime(),
                    "inst-1"
                );
            client.stateChange().entityType("t").entityId("e").previousState("A").newState("B").record();
            assertThat(metrics.snapshot().collectorDroppedShuttingDown()).isEqualTo(1L);
            assertThat(metrics.snapshot().totalCollectorDrops()).isEqualTo(1L);
        }
    }

    @Test
    void multipleDataSourcesRequireExplicitAllowlistWhenJdbcCaptureIsEnabled() {
        contextRunner
            .withPropertyValues(
                "devscope.enabled=true",
                "devscope.capture.jdbc.enabled=true",
                "devscope.storage.directory=" + tempDir.toString().replace("\\", "/")
            )
            .withBean("firstDataSource", DataSource.class, this::h2DataSource)
            .withBean("secondDataSource", DataSource.class, this::h2DataSource)
            .run(ctx -> assertThat(ctx).hasFailed());
    }

    private DataSource h2DataSource() {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:selection-" + System.nanoTime());
        dataSource.setUser("sa");
        return dataSource;
    }
}
