package io.devscope.spring.boot.autoconfigure;

import io.devscope.spring.boot.autoconfigure.capture.AsyncBatchingEvidenceCollector;
import io.devscope.spring.boot.autoconfigure.config.DevScopeAutoConfiguration;
import io.devscope.spring.boot.autoconfigure.config.DevScopeKafkaAutoConfiguration;
import io.devscope.storage.bundle.LocalEvidenceStore;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.annotation.EnableKafka;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/** Same-JVM directional qualification; not a production throughput claim. */
@SpringBootTest(classes = KafkaPerformanceQualificationTest.TestApp.class, properties = {
    "devscope.enabled=true",
    "devscope.capture.kafka.enabled=true",
    "devscope.capture.kafka.producer-template-beans=enabledTemplate",
    "devscope.capture.kafka.listener-beans=enabledRecordFactory,enabledBatchFactory",
    "devscope.service.name=kafka-performance"
})
@EmbeddedKafka(partitions = 1, topics = {
    "kq-disabled-record", "kq-enabled-record", "kq-disabled-batch", "kq-enabled-batch"
}, brokerProperties = {"listeners=PLAINTEXT://localhost:0", "port=0"})
@ImportAutoConfiguration({DevScopeAutoConfiguration.class, DevScopeKafkaAutoConfiguration.class})
class KafkaPerformanceQualificationTest {
    private static final int WARMUPS = 20;
    private static final int SAMPLES = 100;

    @TempDir static Path tempDir;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("devscope.storage.directory", () -> tempDir.toString());
        registry.add("spring.kafka.bootstrap-servers", () -> System.getProperty("spring.embedded.kafka.brokers"));
    }

    @Autowired KafkaTemplate<String, String> enabledTemplate;
    @Autowired KafkaTemplate<String, String> disabledTemplate;
    @Autowired AsyncBatchingEvidenceCollector collector;
    @Autowired LocalEvidenceStore store;

    @Test
    void qualifiesDisabledAndEnabledKafkaPaths() throws Exception {
        Result disabledProducer = measureProducer(disabledTemplate, "kq-disabled-record");
        Result enabledProducer = measureProducer(enabledTemplate, "kq-enabled-record");
        Result disabledRecord = measureRecord(disabledTemplate, "kq-disabled-record", TestApp.DISABLED_RECORD);
        Result enabledRecord = measureRecord(enabledTemplate, "kq-enabled-record", TestApp.ENABLED_RECORD);
        Result disabledBatch = measureBatch(disabledTemplate, "kq-disabled-batch", TestApp.DISABLED_BATCH);
        Result enabledBatch = measureBatch(enabledTemplate, "kq-enabled-batch", TestApp.ENABLED_BATCH);

        collector.flushNow();
        long drops = collector.metricsSnapshot().totalCollectorDrops();
        store.flushAndSync();
        System.out.printf("KAFKA_BENCH producer disabled=%s enabled=%s%n", disabledProducer, enabledProducer);
        System.out.printf("KAFKA_BENCH record disabled=%s enabled=%s%n", disabledRecord, enabledRecord);
        System.out.printf("KAFKA_BENCH batch disabled=%s enabled=%s collectorDrops=%d%n",
            disabledBatch, enabledBatch, drops);
        assertThat(disabledProducer.samples()).isEqualTo(SAMPLES);
        assertThat(enabledProducer.samples()).isEqualTo(SAMPLES);
        assertThat(disabledRecord.samples()).isEqualTo(SAMPLES);
        assertThat(enabledRecord.samples()).isEqualTo(SAMPLES);
        assertThat(disabledBatch.samples()).isEqualTo(SAMPLES);
        assertThat(enabledBatch.samples()).isEqualTo(SAMPLES);
    }

    private Result measureProducer(KafkaTemplate<String, String> template, String topic) throws Exception {
        for (int i = 0; i < WARMUPS; i++) template.send(topic, "warmup-" + i, "value").get(10, TimeUnit.SECONDS);
        return measure(() -> template.send(topic, "sample", "value").get(10, TimeUnit.SECONDS));
    }

    private Result measureRecord(KafkaTemplate<String, String> template, String topic,
                                 ConcurrentHashMap<String, CompletableFuture<Long>> completions) throws Exception {
        for (int i = 0; i < WARMUPS; i++) {
            String id = "warmup-record-" + topic + '-' + i;
            CompletableFuture<Long> completion = new CompletableFuture<>();
            completions.put(id, completion);
            template.send(topic, id, id).get(10, TimeUnit.SECONDS);
            completion.get(10, TimeUnit.SECONDS);
        }
        return measure(() -> {
            String id = "record-" + topic + '-' + System.nanoTime();
            CompletableFuture<Long> completion = new CompletableFuture<>();
            completions.put(id, completion);
            template.send(topic, id, id).get(10, TimeUnit.SECONDS);
            completion.get(10, TimeUnit.SECONDS);
        });
    }

    private Result measureBatch(KafkaTemplate<String, String> template, String topic,
                                ConcurrentHashMap<String, CompletableFuture<Long>> completions) throws Exception {
        for (int i = 0; i < WARMUPS; i++) {
            String id = "warmup-batch-" + topic + '-' + i;
            CompletableFuture<Long> completion = new CompletableFuture<>();
            for (int j = 0; j < 10; j++) {
                String value = j == 0 ? id : id + '-' + j;
                completions.put(value, completion);
                template.send(topic, id + '-' + j, value).get(10, TimeUnit.SECONDS);
            }
            completion.get(10, TimeUnit.SECONDS);
        }
        return measure(() -> {
            String id = "batch-" + topic + '-' + System.nanoTime();
            CompletableFuture<Long> completion = new CompletableFuture<>();
            for (int j = 0; j < 10; j++) {
                String value = j == 0 ? id : id + '-' + j;
                completions.put(value, completion);
                template.send(topic, id + '-' + j, value).get(10, TimeUnit.SECONDS);
            }
            completion.get(10, TimeUnit.SECONDS);
        });
    }

    private Result measure(ThrowingRunnable action) throws Exception {
        long threadId = Thread.currentThread().getId();
        ThreadMXBean threadBean = ManagementFactory.getThreadMXBean();
        long allocationBefore = allocatedBytes(threadId);
        long cpuBefore = threadBean.isCurrentThreadCpuTimeSupported() ? threadBean.getCurrentThreadCpuTime() : -1;
        long gcBefore = gcCount();
        long gcTimeBefore = gcTimeMillis();
        long[] latencies = new long[SAMPLES];
        long startAll = System.nanoTime();
        for (int i = 0; i < SAMPLES; i++) {
            long start = System.nanoTime();
            action.run();
            latencies[i] = System.nanoTime() - start;
        }
        long cpuAfter = threadBean.isCurrentThreadCpuTimeSupported() ? threadBean.getCurrentThreadCpuTime() : -1;
        return new Result(SAMPLES, percentile(latencies, .50), percentile(latencies, .95), percentile(latencies, .99),
            SAMPLES * 1_000_000_000d / (System.nanoTime() - startAll),
            allocatedBytes(threadId) - allocationBefore,
            cpuBefore < 0 || cpuAfter < 0 ? -1 : cpuAfter - cpuBefore,
            gcCount() - gcBefore, gcTimeMillis() - gcTimeBefore);
    }

    private long allocatedBytes(long threadId) {
        ThreadMXBean bean = ManagementFactory.getThreadMXBean();
        if (bean instanceof com.sun.management.ThreadMXBean allocated && allocated.isThreadAllocatedMemorySupported()) {
            if (!allocated.isThreadAllocatedMemoryEnabled()) allocated.setThreadAllocatedMemoryEnabled(true);
            return allocated.getThreadAllocatedBytes(threadId);
        }
        return -1;
    }

    private long gcCount() { return ManagementFactory.getGarbageCollectorMXBeans().stream()
        .mapToLong(GarbageCollectorMXBean::getCollectionCount).filter(v -> v >= 0).sum(); }
    private long gcTimeMillis() { return ManagementFactory.getGarbageCollectorMXBeans().stream()
        .mapToLong(GarbageCollectorMXBean::getCollectionTime).filter(v -> v >= 0).sum(); }
    private long percentile(long[] values, double fraction) {
        long[] copy = Arrays.copyOf(values, values.length);
        Arrays.sort(copy);
        return copy[Math.max(0, (int) Math.ceil(copy.length * fraction) - 1)];
    }

    private interface ThrowingRunnable { void run() throws Exception; }
    private record Result(int samples, long p50Nanos, long p95Nanos, long p99Nanos, double throughput,
                          long allocatedBytes, long cpuNanos, long gcCollections, long gcMillis) { }

    @Configuration
    @EnableKafka
    static class TestApp {
        static final ConcurrentHashMap<String, CompletableFuture<Long>> DISABLED_RECORD = new ConcurrentHashMap<>();
        static final ConcurrentHashMap<String, CompletableFuture<Long>> ENABLED_RECORD = new ConcurrentHashMap<>();
        static final ConcurrentHashMap<String, CompletableFuture<Long>> DISABLED_BATCH = new ConcurrentHashMap<>();
        static final ConcurrentHashMap<String, CompletableFuture<Long>> ENABLED_BATCH = new ConcurrentHashMap<>();

        @Bean ProducerFactory<String, String> producerFactory() {
            HashMap<String, Object> props = new HashMap<>();
            props.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, System.getProperty("spring.embedded.kafka.brokers"));
            props.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
            props.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
            return new DefaultKafkaProducerFactory<>(props);
        }
        @Bean KafkaTemplate<String, String> enabledTemplate(ProducerFactory<String, String> factory) { return new KafkaTemplate<>(factory); }
        @Bean KafkaTemplate<String, String> disabledTemplate(ProducerFactory<String, String> factory) { return new KafkaTemplate<>(factory); }

        @Bean ConsumerFactory<String, String> consumerFactory() {
            HashMap<String, Object> props = new HashMap<>();
            props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, System.getProperty("spring.embedded.kafka.brokers"));
            props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
            props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
            props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
            return new DefaultKafkaConsumerFactory<>(props);
        }
        @Bean ConcurrentKafkaListenerContainerFactory<String, String> enabledRecordFactory(ConsumerFactory<String, String> cf) {
            var f = new ConcurrentKafkaListenerContainerFactory<String, String>(); f.setConsumerFactory(cf); return f;
        }
        @Bean ConcurrentKafkaListenerContainerFactory<String, String> disabledRecordFactory(ConsumerFactory<String, String> cf) {
            var f = new ConcurrentKafkaListenerContainerFactory<String, String>(); f.setConsumerFactory(cf); return f;
        }
        @Bean ConcurrentKafkaListenerContainerFactory<String, String> enabledBatchFactory(ConsumerFactory<String, String> cf) {
            var f = new ConcurrentKafkaListenerContainerFactory<String, String>(); f.setConsumerFactory(cf); f.setBatchListener(true); return f;
        }
        @Bean ConcurrentKafkaListenerContainerFactory<String, String> disabledBatchFactory(ConsumerFactory<String, String> cf) {
            var f = new ConcurrentKafkaListenerContainerFactory<String, String>(); f.setConsumerFactory(cf); f.setBatchListener(true); return f;
        }

        @Bean DisabledRecordListener disabledRecordListener() { return new DisabledRecordListener(); }
        @Bean EnabledRecordListener enabledRecordListener() { return new EnabledRecordListener(); }
        @Bean DisabledBatchListener disabledBatchListener() { return new DisabledBatchListener(); }
        @Bean EnabledBatchListener enabledBatchListener() { return new EnabledBatchListener(); }

        private static void complete(ConcurrentHashMap<String, CompletableFuture<Long>> map, String value) {
            CompletableFuture<Long> future = map.remove(value);
            if (future != null) future.complete(0L);
        }
        private static void completeBatch(ConcurrentHashMap<String, CompletableFuture<Long>> map,
                                          List<String> values) {
            if (!values.isEmpty()) complete(map, values.get(0));
        }

        static final class DisabledRecordListener {
            @KafkaListener(topics = "kq-disabled-record", groupId = "kq-disabled-record", containerFactory = "disabledRecordFactory")
            public void receive(String value) { complete(DISABLED_RECORD, value); }
        }
        static final class EnabledRecordListener {
            @KafkaListener(topics = "kq-enabled-record", groupId = "kq-enabled-record", containerFactory = "enabledRecordFactory")
            public void receive(String value) { complete(ENABLED_RECORD, value); }
        }
        static final class DisabledBatchListener {
            @KafkaListener(topics = "kq-disabled-batch", groupId = "kq-disabled-batch", containerFactory = "disabledBatchFactory")
            public void receive(List<String> values) { completeBatch(DISABLED_BATCH, values); }
        }
        static final class EnabledBatchListener {
            @KafkaListener(topics = "kq-enabled-batch", groupId = "kq-enabled-batch", containerFactory = "enabledBatchFactory")
            public void receive(List<String> values) { completeBatch(ENABLED_BATCH, values); }
        }
    }
}
