package io.devscope.spring.boot.autoconfigure.config;

import io.devscope.core.id.IdGenerator;
import io.devscope.spring.boot.autoconfigure.capture.DefaultDevScopeClient;
import io.devscope.spring.boot.autoconfigure.tx.DevScopeTransactionExecutionListener;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.transaction.ConfigurableTransactionManager;

/**
 * Auto-configuration attaching {@link DevScopeTransactionExecutionListener} to all
 * {@link ConfigurableTransactionManager} beans.
 */
@AutoConfiguration(after = DevScopeAutoConfiguration.class)
@Conditional(DevScopeEnabledCondition.class)
@ConditionalOnClass(ConfigurableTransactionManager.class)
@ConditionalOnBean(DefaultDevScopeClient.class)
public class DevScopeTransactionAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public DevScopeTransactionExecutionListener devScopeTransactionExecutionListener(
        DefaultDevScopeClient client,
        DevScopeProperties properties,
        IdGenerator idGenerator
    ) {
        return new DevScopeTransactionExecutionListener(client, properties, idGenerator);
    }

    @Bean
    public static BeanPostProcessor devScopeTransactionManagerListenerRegistrar(
        ObjectProvider<DevScopeTransactionExecutionListener> listenerProvider
    ) {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String beanName) throws BeansException {
                if (bean instanceof ConfigurableTransactionManager txManager) {
                    txManager.addListener(listenerProvider.getObject());
                }
                return bean;
            }
        };
    }
}
