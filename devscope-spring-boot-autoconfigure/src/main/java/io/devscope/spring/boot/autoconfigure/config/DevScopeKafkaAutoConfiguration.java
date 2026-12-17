package io.devscope.spring.boot.autoconfigure.config;

import io.devscope.core.privacy.IdentifierTokenizer;
import io.devscope.spring.boot.autoconfigure.capture.DefaultDevScopeClient;
import io.devscope.spring.boot.autoconfigure.kafka.DevScopeKafkaBeanPostProcessor;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;

import org.springframework.kafka.core.KafkaTemplate;

/** Explicit opt-in Spring Kafka instrumentation. */
@AutoConfiguration(after = DevScopeAutoConfiguration.class)
@Conditional(DevScopeEnabledCondition.class)
@ConditionalOnClass(KafkaTemplate.class)
@ConditionalOnBean(DefaultDevScopeClient.class)
@ConditionalOnProperty(prefix = "devscope.capture.kafka", name = "enabled", havingValue = "true")
public class DevScopeKafkaAutoConfiguration {
    @Bean
    public static DevScopeKafkaBeanPostProcessor devScopeKafkaBeanPostProcessor(
        DefaultDevScopeClient client,
        DevScopeProperties properties,
        org.springframework.beans.factory.ObjectProvider<IdentifierTokenizer> tokenizer,
        org.springframework.beans.factory.config.ConfigurableListableBeanFactory beanFactory
    ) {
        return new DevScopeKafkaBeanPostProcessor(client, properties, tokenizer.getIfAvailable(), beanFactory);
    }
}
