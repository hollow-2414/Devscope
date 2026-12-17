package io.devscope.spring.boot.autoconfigure.config;

import io.devscope.spring.boot.autoconfigure.aop.DevScopeObservedBeanPostProcessor;
import io.devscope.spring.boot.autoconfigure.async.DevScopeTaskDecorator;
import io.devscope.spring.boot.autoconfigure.capture.DefaultDevScopeClient;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.core.task.TaskDecorator;

/**
 * Auto-configuration for opt-in {@code @DevScopeObserved} interception and async
 * {@link TaskDecorator} scope propagation.
 */
@AutoConfiguration(after = DevScopeAutoConfiguration.class)
@Conditional(DevScopeEnabledCondition.class)
@ConditionalOnBean(DefaultDevScopeClient.class)
public class DevScopeAopAndAsyncAutoConfiguration {

    @Bean
    @ConditionalOnClass(ProxyFactory.class)
    @ConditionalOnMissingBean
    public static DevScopeObservedBeanPostProcessor devScopeObservedBeanPostProcessor(
        ObjectProvider<DefaultDevScopeClient> clientProvider,
        ObjectProvider<DevScopeProperties> propertiesProvider
    ) {
        return new DevScopeObservedBeanPostProcessor(clientProvider, propertiesProvider);
    }

    @Bean
    @ConditionalOnClass(TaskDecorator.class)
    @ConditionalOnMissingBean(TaskDecorator.class)
    public DevScopeTaskDecorator devScopeTaskDecorator(DefaultDevScopeClient client) {
        return new DevScopeTaskDecorator(client);
    }
}
