package io.devscope.spring.boot.autoconfigure;

import io.devscope.spring.boot.autoconfigure.capture.AsyncBatchingEvidenceCollector;
import io.devscope.spring.boot.autoconfigure.config.DevScopeAopAndAsyncAutoConfiguration;
import io.devscope.spring.boot.autoconfigure.config.DevScopeAutoConfiguration;
import io.devscope.spring.boot.autoconfigure.config.DevScopeJdbcAutoConfiguration;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import javax.sql.DataSource;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.nio.file.Path;
import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;

/** Directional, same-JVM overhead sample; not a production throughput claim. */
@SpringBootTest(classes = JdbcExecutionOverheadBenchmarkTest.TestApp.class, properties = {
    "devscope.enabled=true", "devscope.capture.jdbc.enabled=true", "devscope.service.name=jdbc-benchmark"
})
@ImportAutoConfiguration({DevScopeAutoConfiguration.class, DevScopeJdbcAutoConfiguration.class,
    DevScopeAopAndAsyncAutoConfiguration.class})
class JdbcExecutionOverheadBenchmarkTest {
    @TempDir static Path tempDir;
    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("devscope.storage.directory", () -> tempDir.toString());
    }

    @Autowired DataSource dataSource;
    @Autowired AsyncBatchingEvidenceCollector collector;

    @Test
    void measuresDisabledAndEnabledJdbcCapture() throws Exception {
        BenchmarkResult disabled = measure(dataSource.unwrap(DataSource.class), 100, 500);
        BenchmarkResult enabled = measure(dataSource, 100, 500);
        collector.flushNow();
        var metrics = collector.metricsSnapshot();
        System.out.printf("JDBC_BENCH disabled=%s enabled=%s collectorDrops=%d%n",
            disabled, enabled, metrics.totalCollectorDrops());
        assertThat(disabled.samples()).isEqualTo(500);
        assertThat(enabled.samples()).isEqualTo(500);
    }

    private BenchmarkResult measure(DataSource source, int warmups, int samples) throws Exception {
        for (int i = 0; i < warmups; i++) execute(source);
        long[] latencies = new long[samples];
        long threadId = Thread.currentThread().getId();
        ThreadMXBean threadBean = ManagementFactory.getThreadMXBean();
        long allocationBefore = allocatedBytes(threadId);
        long cpuBefore = threadBean.isCurrentThreadCpuTimeSupported() ? threadBean.getCurrentThreadCpuTime() : -1;
        long gcBefore = gcCount();
        long gcTimeBefore = gcTimeMillis();
        for (int i = 0; i < samples; i++) {
            long start = System.nanoTime();
            execute(source);
            latencies[i] = System.nanoTime() - start;
        }
        long cpuAfter = threadBean.isCurrentThreadCpuTimeSupported() ? threadBean.getCurrentThreadCpuTime() : -1;
        return new BenchmarkResult(samples, percentile(latencies, .50), percentile(latencies, .95),
            percentile(latencies, .99), allocatedBytes(threadId) - allocationBefore,
            gcCount() - gcBefore, gcTimeMillis() - gcTimeBefore,
            cpuBefore < 0 || cpuAfter < 0 ? -1 : cpuAfter - cpuBefore);
    }

    private void execute(DataSource source) throws Exception {
        try (var connection = source.getConnection(); var statement = connection.createStatement()) {
            statement.execute("SELECT 1");
        }
    }

    private long allocatedBytes(long threadId) {
        ThreadMXBean bean = ManagementFactory.getThreadMXBean();
        if (bean instanceof com.sun.management.ThreadMXBean allocated && allocated.isThreadAllocatedMemorySupported()) {
            if (!allocated.isThreadAllocatedMemoryEnabled()) allocated.setThreadAllocatedMemoryEnabled(true);
            return allocated.getThreadAllocatedBytes(threadId);
        }
        return -1;
    }

    private long gcCount() {
        return ManagementFactory.getGarbageCollectorMXBeans().stream().mapToLong(GarbageCollectorMXBean::getCollectionCount)
            .filter(value -> value >= 0).sum();
    }

    private long gcTimeMillis() {
        return ManagementFactory.getGarbageCollectorMXBeans().stream().mapToLong(GarbageCollectorMXBean::getCollectionTime)
            .filter(value -> value >= 0).sum();
    }

    private long percentile(long[] values, double fraction) {
        long[] copy = Arrays.copyOf(values, values.length);
        Arrays.sort(copy);
        return copy[Math.max(0, (int) Math.ceil(copy.length * fraction) - 1)];
    }

    private record BenchmarkResult(int samples, long p50Nanos, long p95Nanos, long p99Nanos,
                                   long allocatedBytes, long gcCollections, long gcMillis, long cpuNanos) { }

    @Configuration
    static class TestApp {
        @Bean DataSource dataSource() {
            JdbcDataSource ds = new JdbcDataSource();
            ds.setURL("jdbc:h2:mem:devscope-benchmark;DB_CLOSE_DELAY=-1");
            ds.setUser("sa");
            return ds;
        }
    }
}
