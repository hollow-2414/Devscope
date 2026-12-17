package io.devscope.spring.boot.autoconfigure;

import io.devscope.api.evidence.EventType;
import io.devscope.api.evidence.Outcome;
import io.devscope.spring.boot.autoconfigure.capture.AsyncBatchingEvidenceCollector;
import io.devscope.spring.boot.autoconfigure.config.DevScopeAutoConfiguration;
import io.devscope.spring.boot.autoconfigure.config.DevScopeJdbcAutoConfiguration;
import io.devscope.spring.boot.autoconfigure.config.DevScopeAopAndAsyncAutoConfiguration;
import io.devscope.spring.boot.autoconfigure.config.DevScopeTransactionAutoConfiguration;
import io.devscope.spring.boot.autoconfigure.async.DevScopeTaskDecorator;
import io.devscope.storage.bundle.LocalEvidenceStore;
import io.devscope.storage.query.EvidenceQuery;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import javax.sql.DataSource;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(
    classes = JdbcExecutionIntegrationTest.TestApp.class,
    properties = {
        "devscope.enabled=true",
        "devscope.capture.jdbc.enabled=true",
        "devscope.service.name=jdbc-test"
    }
)
@ImportAutoConfiguration({ DevScopeAutoConfiguration.class, DevScopeJdbcAutoConfiguration.class,
    DevScopeAopAndAsyncAutoConfiguration.class, DevScopeTransactionAutoConfiguration.class })
class JdbcExecutionIntegrationTest {
    @TempDir
    static Path tempDir;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("devscope.storage.directory", () -> tempDir.toString());
    }

    @Autowired DataSource dataSource;
    @Autowired AsyncBatchingEvidenceCollector collector;
    @Autowired LocalEvidenceStore store;
    @Autowired DataSourceTransactionManager transactionManager;
    @Autowired DevScopeTaskDecorator taskDecorator;

    @Test
    void capturesPreparedCallableAndBatchExecutionWithoutRawSql() throws Exception {
        ensureTable();
        assertThat(dataSource.isWrapperFor(DataSource.class)).isTrue();
        assertThat(dataSource.unwrap(DataSource.class)).isNotSameAs(dataSource);
        try (var connection = dataSource.getConnection()) {
            try (var prepared = connection.prepareStatement("INSERT INTO records(id, note) VALUES (?, 'secret')")) {
                prepared.setInt(1, 1);
                prepared.executeUpdate();
                prepared.setInt(1, 2);
                prepared.addBatch();
                prepared.executeLargeBatch();
            }
            try (var statement = connection.createStatement()) {
                statement.addBatch("INSERT INTO records(id, note) VALUES (3, 'batch-secret')");
                statement.executeBatch();
            }
            try (var statement = connection.createStatement()) {
                statement.executeLargeUpdate("INSERT INTO records(id, note) VALUES (4, 'large-secret')");
            }
            try (var callable = connection.prepareCall("CALL 1")) {
                callable.execute();
            }
        }
        flush();

        var events = dbEvents();
        assertThat(events).isNotEmpty();
        assertThat(events).allSatisfy(event -> {
            assertThat(event.operation().outcome()).isIn(Outcome.SUCCESS, Outcome.FAILURE);
            assertThat(event.attributes()).doesNotContainKey("db.statement");
            assertThat(event.attributes().get("db.statement.fingerprint").toString()).doesNotContain("secret");
        });
        assertThat(events).anyMatch(event -> event.attributes().containsKey("db.batch.size"));
    }

    @Test
    void preservesOriginalJdbcFailureAndCapturesFailureOutcome() throws Exception {
        try (var connection = dataSource.getConnection(); var statement = connection.createStatement()) {
            assertThatThrownBy(() -> statement.execute("SELECT * FROM missing_table"))
                .isInstanceOf(SQLException.class);
        }
        flush();
        assertThat(dbEvents()).anyMatch(event -> event.operation().outcome() == Outcome.FAILURE);
    }

    @Test
    void keepsStatementExecutionSeparateFromCommitAndRollback() throws Exception {
        ensureTable();
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            try (var connection = dataSource.getConnection(); var statement = connection.prepareStatement(
                "INSERT INTO records(id, note) VALUES (?, ?)");) {
                statement.setInt(1, 10); statement.setString(2, "committed"); statement.executeUpdate();
            } catch (SQLException ex) { throw new IllegalStateException(ex); }
        });
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            try (var connection = dataSource.getConnection(); var statement = connection.prepareStatement(
                "INSERT INTO records(id, note) VALUES (?, ?)");) {
                statement.setInt(1, 11); statement.setString(2, "rolled-back"); statement.executeUpdate();
                status.setRollbackOnly();
            } catch (SQLException ex) { throw new IllegalStateException(ex); }
        });
        flush();
        var events = store.query(EvidenceQuery.builder().limit(200).build()).events();
        assertThat(events).anyMatch(e -> e.eventType() == EventType.DB_CLIENT && e.operation().outcome() == Outcome.SUCCESS);
        assertThat(events).anyMatch(e -> e.eventType() == EventType.TRANSACTION_COMMIT);
        assertThat(events).anyMatch(e -> e.eventType() == EventType.TRANSACTION_ROLLBACK);
        assertThat(events.stream().filter(e -> e.eventType() == EventType.DB_CLIENT)
            .allMatch(e -> e.eventType() != EventType.TRANSACTION_COMMIT)).isTrue();
    }

    @Test
    void asyncExecutionDoesNotInheritSubmittingTransactionId() throws Exception {
        ensureTable();
        CountDownLatch done = new CountDownLatch(1);
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            Thread thread = new Thread(taskDecorator.decorate(() -> {
                try (var connection = dataSource.getConnection(); var statement = connection.createStatement()) {
                    statement.execute("SELECT 1");
                } catch (SQLException ex) { throw new IllegalStateException(ex); }
                done.countDown();
            }));
            thread.start();
            try { assertThat(done.await(5, TimeUnit.SECONDS)).isTrue(); } catch (InterruptedException ex) {
                Thread.currentThread().interrupt(); throw new IllegalStateException(ex);
            }
        });
        flush();
        assertThat(dbEvents()).anyMatch(e -> e.execution().transactionId().isEmpty());
    }

    private void flush() throws InterruptedException {
        collector.flushNow();
        store.flushAndSync();
    }

    private void ensureTable() throws SQLException {
        try (var connection = dataSource.getConnection(); var statement = connection.createStatement()) {
            statement.execute("CREATE TABLE IF NOT EXISTS records (id INT PRIMARY KEY, note VARCHAR(32))");
        }
    }

    private List<io.devscope.evidence.model.EvidenceEvent> dbEvents() throws Exception {
        return store.query(EvidenceQuery.builder().eventType(EventType.DB_CLIENT).limit(200).build()).events();
    }

    @Configuration
    static class TestApp {
        @Bean DataSource dataSource() {
            JdbcDataSource ds = new JdbcDataSource();
            ds.setURL("jdbc:h2:mem:devscope;DB_CLOSE_DELAY=-1");
            ds.setUser("sa");
            return ds;
        }

        @Bean DataSourceTransactionManager transactionManager(DataSource dataSource) {
            return new DataSourceTransactionManager(dataSource);
        }
    }
}
