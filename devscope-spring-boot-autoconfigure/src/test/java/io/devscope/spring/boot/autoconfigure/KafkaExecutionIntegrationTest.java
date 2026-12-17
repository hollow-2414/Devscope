package io.devscope.spring.boot.autoconfigure;

import io.devscope.api.evidence.EventType;
import io.devscope.spring.boot.autoconfigure.config.DevScopeAutoConfiguration;
import io.devscope.spring.boot.autoconfigure.config.DevScopeKafkaAutoConfiguration;
import io.devscope.spring.boot.autoconfigure.capture.AsyncBatchingEvidenceCollector;
import io.devscope.storage.bundle.LocalEvidenceStore;
import io.devscope.storage.query.EvidenceQuery;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.internals.RecordHeaders;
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

import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(classes = KafkaExecutionIntegrationTest.TestApp.class, properties = {
    "devscope.enabled=true", "devscope.capture.kafka.enabled=true", "devscope.service.name=kafka-test"
})
@EmbeddedKafka(partitions = 1, topics = "devscope-events", brokerProperties = {"listeners=PLAINTEXT://localhost:0", "port=0"})
@ImportAutoConfiguration({DevScopeAutoConfiguration.class, DevScopeKafkaAutoConfiguration.class})
class KafkaExecutionIntegrationTest {
    @TempDir static Path tempDir;
    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("devscope.storage.directory", () -> tempDir.toString());
        registry.add("spring.kafka.bootstrap-servers", () -> System.getProperty("spring.embedded.kafka.brokers"));
    }

    @Autowired KafkaTemplate<String, String> template;
    @Autowired AsyncBatchingEvidenceCollector collector;
    @Autowired LocalEvidenceStore store;

    @Test
    void capturesProducerAndConsumerLifecycleWithoutPayload() throws Exception {
        template.send("devscope-events", "secret-key", "secret-payload").get(10, TimeUnit.SECONDS);
        assertThat(TestApp.LATCH.await(10, TimeUnit.SECONDS)).isTrue();
        collector.flushNow();
        store.flushAndSync();
        var events = store.query(EvidenceQuery.builder().limit(100).build()).events();
        assertThat(events).extracting(e -> e.eventType()).contains(EventType.MESSAGE_PUBLISH, EventType.MESSAGE_CONSUME);
        assertThat(events).allSatisfy(event -> assertThat(event.attributes().toString()).doesNotContain("secret-payload", "secret-key"));
    }

    @Test
    void doesNotPersistConfiguredMessageIdRawWithoutTokenizer() throws Exception {
        var headers = new RecordHeaders().add("devscope-message-id", "raw-message-id".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        template.send(new ProducerRecord<String, String>("devscope-events", null, "key", "value", headers))
            .get(10, TimeUnit.SECONDS);
        collector.flushNow();
        store.flushAndSync();
        var events = store.query(EvidenceQuery.builder().limit(100).build()).events();
        assertThat(events).allSatisfy(event -> assertThat(event.attributes().toString()).doesNotContain("raw-message-id"));
    }

    @Configuration
    @EnableKafka
    static class TestApp {
        static final CountDownLatch LATCH = new CountDownLatch(1);

        @Bean ProducerFactory<String, String> producerFactory() {
            HashMap<String, Object> props = new HashMap<>();
            props.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, System.getProperty("spring.embedded.kafka.brokers"));
            props.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
            props.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
            return new DefaultKafkaProducerFactory<>(props);
        }

        @Bean KafkaTemplate<String, String> kafkaTemplate(ProducerFactory<String, String> factory) {
            return new KafkaTemplate<>(factory);
        }

        @Bean ConsumerFactory<String, String> consumerFactory() {
            HashMap<String, Object> props = new HashMap<>();
            props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, System.getProperty("spring.embedded.kafka.brokers"));
            props.put(ConsumerConfig.GROUP_ID_CONFIG, "devscope-test");
            props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
            props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
            props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
            return new DefaultKafkaConsumerFactory<>(props);
        }

        @Bean ConcurrentKafkaListenerContainerFactory<String, String> kafkaListenerContainerFactory(
            ConsumerFactory<String, String> factory) {
            var factoryBean = new ConcurrentKafkaListenerContainerFactory<String, String>();
            factoryBean.setConsumerFactory(factory);
            return factoryBean;
        }

        @Bean TestListener testListener() { return new TestListener(); }
    }

    static class TestListener {
        @KafkaListener(topics = "devscope-events", groupId = "devscope-test")
        public void consume(String value) { TestApp.LATCH.countDown(); }
    }
}
