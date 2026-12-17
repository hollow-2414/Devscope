package io.devscope.spring.boot.autoconfigure.kafka;

import io.devscope.api.evidence.EventType;
import io.devscope.api.evidence.OperationKind;
import io.devscope.api.evidence.Outcome;
import io.devscope.core.privacy.IdentifierTokenizer;
import io.devscope.evidence.model.AttributeValue;
import io.devscope.spring.boot.autoconfigure.capture.AsyncBatchingEvidenceCollector;
import io.devscope.spring.boot.autoconfigure.capture.DefaultDevScopeClient;
import io.devscope.spring.boot.autoconfigure.config.DevScopeProperties;
import io.devscope.storage.bundle.LocalEvidenceStore;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.config.AbstractKafkaListenerContainerFactory;
import org.springframework.kafka.listener.BatchInterceptor;
import org.springframework.kafka.listener.RecordInterceptor;
import org.apache.kafka.clients.consumer.Consumer;
import org.springframework.kafka.support.SendResult;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/** Opt-in Spring Kafka interception that never serializes Kafka payloads or keys. */
public final class DevScopeKafkaBeanPostProcessor implements BeanPostProcessor {
    private final DefaultDevScopeClient client;
    private final DevScopeProperties properties;
    private final IdentifierTokenizer tokenizer;
    private final org.springframework.beans.factory.config.ConfigurableListableBeanFactory beanFactory;

    public DevScopeKafkaBeanPostProcessor(DefaultDevScopeClient client, DevScopeProperties properties,
                                          IdentifierTokenizer tokenizer,
                                          org.springframework.beans.factory.config.ConfigurableListableBeanFactory beanFactory) {
        this.client = client;
        this.properties = properties;
        this.tokenizer = tokenizer;
        this.beanFactory = beanFactory;
    }

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) throws BeansException {
        if (isInfrastructure(bean) || java.lang.reflect.Proxy.isProxyClass(bean.getClass())) return bean;
        var cfg = properties.getCapture().getKafka();
        if (bean instanceof KafkaTemplate<?, ?>) {
            if (!cfg.getProducerTemplateBeans().isEmpty() && !cfg.getProducerTemplateBeans().contains(beanName)) return bean;
            if (cfg.getProducerTemplateBeans().isEmpty()
                && beanFactory.getBeanNamesForType(KafkaTemplate.class, true, false).length != 1) {
                throw new IllegalStateException("DevScope Kafka capture requires producer-template-beans when multiple KafkaTemplate beans exist");
            }
            return proxy(bean, new ProducerInterceptor(cfg.getMaxMetadataStringLength(), cfg.getMessageIdHeader()));
        }
        if (bean instanceof AbstractKafkaListenerContainerFactory<?, ?, ?> factory) {
            if (!cfg.getListenerBeans().isEmpty() && !cfg.getListenerBeans().contains(beanName)) return bean;
            if (cfg.getListenerBeans().isEmpty()
                && beanFactory.getBeanNamesForType(AbstractKafkaListenerContainerFactory.class, true, false).length != 1) {
                throw new IllegalStateException("DevScope Kafka capture requires listener-beans when multiple listener container factories exist");
            }
            installContainerInterceptors(factory, cfg.getMaxMetadataStringLength(), cfg.getMessageIdHeader());
            return bean;
        }
        return bean;
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private void installContainerInterceptors(AbstractKafkaListenerContainerFactory factory, int maxLength, String header) {
        try {
            var recordField = AbstractKafkaListenerContainerFactory.class.getDeclaredField("recordInterceptor");
            var batchField = AbstractKafkaListenerContainerFactory.class.getDeclaredField("batchInterceptor");
            recordField.setAccessible(true);
            batchField.setAccessible(true);
            RecordInterceptor existingRecord = (RecordInterceptor) recordField.get(factory);
            BatchInterceptor existingBatch = (BatchInterceptor) batchField.get(factory);
            factory.setRecordInterceptor(new SafeRecordInterceptor(existingRecord, maxLength, header));
            factory.setBatchInterceptor(new SafeBatchInterceptor(existingBatch, maxLength, header));
        } catch (ReflectiveOperationException ignored) {
            // A framework-internal change must never replace application configuration.
        }
    }

    private Object proxy(Object bean, MethodInterceptor interceptor) {
        ProxyFactory factory = new ProxyFactory(bean);
        factory.setProxyTargetClass(true);
        factory.addAdvice(interceptor);
        return factory.getProxy(bean.getClass().getClassLoader());
    }

    private boolean isInfrastructure(Object bean) {
        return bean instanceof DefaultDevScopeClient || bean instanceof DevScopeProperties
            || bean instanceof AsyncBatchingEvidenceCollector || bean instanceof LocalEvidenceStore
            || bean instanceof DevScopeKafkaBeanPostProcessor;
    }

    private final class ProducerInterceptor implements MethodInterceptor {
        private final int maxLength;
        private final String messageIdHeader;
        ProducerInterceptor(int maxLength, String messageIdHeader) { this.maxLength = maxLength; this.messageIdHeader = messageIdHeader; }

        @Override
        public Object invoke(MethodInvocation invocation) throws Throwable {
            if (!isSend(invocation.getMethod())) return invocation.proceed();
            ProducerRecord<?, ?> record = producerRecord(invocation.getArguments());
            long start = System.nanoTime();
            emitPublish(record, "ATTEMPT", Outcome.UNKNOWN, null, start);
            Object result;
            try {
                result = invocation.proceed();
            } catch (Throwable failure) {
                emitPublish(record, "COMPLETE", Outcome.FAILURE, failure, start);
                throw failure;
            }
            if (result instanceof CompletableFuture<?> future) {
                future.whenComplete((value, failure) -> {
                    RecordMetadata metadata = null;
                    if (value instanceof SendResult<?, ?> send) metadata = send.getRecordMetadata();
                    emitPublish(record, "COMPLETE", failure == null ? Outcome.SUCCESS : Outcome.FAILURE, failure, start, metadata);
                });
            }
            return result;
        }

        private boolean isSend(Method method) { return method.getName().startsWith("send") && !method.getName().equals("sendOffsetsToTransaction"); }
        private ProducerRecord<?, ?> producerRecord(Object[] args) {
            for (Object arg : args) if (arg instanceof ProducerRecord<?, ?> record) return record;
            if (args.length > 0 && args[0] instanceof String topic) return new ProducerRecord<Object, Object>(bounded(topic), null, null);
            return null;
        }
        private void emitPublish(ProducerRecord<?, ?> record, String phase, Outcome outcome, Throwable failure, long start) {
            emitPublish(record, phase, outcome, failure, start, null);
        }
        private void emitPublish(ProducerRecord<?, ?> record, String phase, Outcome outcome, Throwable failure, long start, RecordMetadata metadata) {
            Map<String, AttributeValue> attrs = base(record, phase, failure, start, messageIdHeader, maxLength);
            if (metadata != null) {
                attrs.put("messaging.partition", AttributeValue.ofInteger(metadata.partition()));
                attrs.put("messaging.offset", AttributeValue.ofInteger(metadata.offset()));
            }
            client.emitRawEvent(EventType.MESSAGE_PUBLISH, "kafka.publish", OperationKind.PRODUCER, outcome,
                null, null, attrs, java.util.List.of(), Set.of());
        }
    }

    private final class SafeRecordInterceptor implements RecordInterceptor<Object, Object> {
        private final RecordInterceptor<Object, Object> delegate;
        private final int maxLength;
        private final String header;
        SafeRecordInterceptor(RecordInterceptor<Object, Object> delegate, int maxLength, String header) {
            this.delegate = delegate; this.maxLength = maxLength; this.header = header;
        }
        @Override public ConsumerRecord<Object, Object> intercept(ConsumerRecord<Object, Object> record, Consumer<Object, Object> consumer) {
            ConsumerRecord<Object, Object> selected = delegate == null ? record : delegate.intercept(record, consumer);
            if (selected != null) emitConsume(new ConsumerMetadata(selected, 1), "RECEIVE", Outcome.UNKNOWN, null, System.nanoTime());
            return selected;
        }
        @Override public void success(ConsumerRecord<Object, Object> record, Consumer<Object, Object> consumer) {
            if (delegate != null) delegate.success(record, consumer);
            emitConsume(new ConsumerMetadata(record, 1), "COMPLETE", Outcome.SUCCESS, null, System.nanoTime());
        }
        @Override public void failure(ConsumerRecord<Object, Object> record, Exception exception, Consumer<Object, Object> consumer) {
            if (delegate != null) delegate.failure(record, exception, consumer);
            emitConsume(new ConsumerMetadata(record, 1), "COMPLETE", Outcome.FAILURE, exception, System.nanoTime());
        }
        private void emitConsume(ConsumerMetadata metadata, String phase, Outcome outcome, Throwable failure, long start) {
            Map<String, AttributeValue> attrs = base(metadata.record(), phase, failure, start, header, maxLength);
            client.emitRawEvent(EventType.MESSAGE_CONSUME, "kafka.consume", OperationKind.CONSUMER, outcome,
                null, null, attrs, java.util.List.of(), Set.of());
        }
    }

    private final class SafeBatchInterceptor implements BatchInterceptor<Object, Object> {
        private final BatchInterceptor<Object, Object> delegate;
        private final int maxLength;
        private final String header;
        SafeBatchInterceptor(BatchInterceptor<Object, Object> delegate, int maxLength, String header) {
            this.delegate = delegate; this.maxLength = maxLength; this.header = header;
        }
        @Override public ConsumerRecords<Object, Object> intercept(ConsumerRecords<Object, Object> records, Consumer<Object, Object> consumer) {
            ConsumerRecords<Object, Object> selected = delegate == null ? records : delegate.intercept(records, consumer);
            if (selected != null && selected.iterator().hasNext()) {
                emit(selected.iterator().next(), "RECEIVE", Outcome.UNKNOWN, null, selected.count());
            }
            return selected;
        }
        @Override public void success(ConsumerRecords<Object, Object> records, Consumer<Object, Object> consumer) {
            if (delegate != null) delegate.success(records, consumer);
            if (records.iterator().hasNext()) emit(records.iterator().next(), "COMPLETE", Outcome.SUCCESS, null, records.count());
        }
        @Override public void failure(ConsumerRecords<Object, Object> records, Exception exception, Consumer<Object, Object> consumer) {
            if (delegate != null) delegate.failure(records, exception, consumer);
            if (records.iterator().hasNext()) emit(records.iterator().next(), "COMPLETE", Outcome.FAILURE, exception, records.count());
        }
        private void emit(ConsumerRecord<Object, Object> record, String phase, Outcome outcome, Throwable failure, int count) {
            Map<String, AttributeValue> attrs = base(record, phase, failure, System.nanoTime(), header, maxLength);
            attrs.put("messaging.batch.size", AttributeValue.ofInteger(count));
            client.emitRawEvent(EventType.MESSAGE_CONSUME, "kafka.consume", OperationKind.CONSUMER, outcome,
                null, null, attrs, java.util.List.of(), Set.of());
        }
    }

    private Map<String, AttributeValue> base(ProducerRecord<?, ?> record, String phase, Throwable failure, long start,
                                             String messageIdHeader, int maxLength) {
        Map<String, AttributeValue> attrs = new LinkedHashMap<>();
        attrs.put("messaging.system", AttributeValue.ofEnum("KAFKA"));
        attrs.put("messaging.phase", AttributeValue.ofEnum(phase));
        if (record != null) {
            attrs.put("messaging.destination", AttributeValue.ofString(bounded(record.topic())));
            if (record.partition() != null) attrs.put("messaging.partition", AttributeValue.ofInteger(record.partition()));
            addMessageId(attrs, record.headers(), messageIdHeader, maxLength);
        }
        addFailure(attrs, failure);
        attrs.put("messaging.duration.nanos", AttributeValue.ofInteger(Math.max(0L, System.nanoTime() - start)));
        return attrs;
    }

    private Map<String, AttributeValue> base(ConsumerRecord<?, ?> record, String phase, Throwable failure, long start,
                                             String messageIdHeader, int maxLength) {
        Map<String, AttributeValue> attrs = base((ProducerRecord<?, ?>) null, phase, failure, start, messageIdHeader, maxLength);
        if (record != null) {
            attrs.put("messaging.destination", AttributeValue.ofString(bounded(record.topic())));
            attrs.put("messaging.partition", AttributeValue.ofInteger(record.partition()));
            attrs.put("messaging.offset", AttributeValue.ofInteger(record.offset()));
            addMessageId(attrs, record.headers(), messageIdHeader, maxLength);
        }
        return attrs;
    }

    private void addMessageId(Map<String, AttributeValue> attrs, org.apache.kafka.common.header.Headers headers, String name, int maxLength) {
        if (headers == null) return;
        var header = headers.lastHeader(name);
        if (header == null) return;
        byte[] value = header.value();
        if (value == null || value.length == 0 || value.length > maxLength || tokenizer == null) return;
        try { attrs.put("messaging.message.id", AttributeValue.ofTokenizedId(tokenizer.tokenize(new String(value, StandardCharsets.UTF_8)))); }
        catch (RuntimeException ignored) { }
    }

    private static void addFailure(Map<String, AttributeValue> attrs, Throwable failure) {
        if (failure != null) attrs.put("messaging.exception.type", AttributeValue.ofString(failure.getClass().getName()));
    }
    private String bounded(String value) { return value == null ? "" : value.length() <= properties.getCapture().getKafka().getMaxMetadataStringLength() ? value : value.substring(0, properties.getCapture().getKafka().getMaxMetadataStringLength()); }
    private record ConsumerMetadata(ConsumerRecord<?, ?> record, int batchSize) { }
}
