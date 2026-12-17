package io.devscope.spring.boot.autoconfigure.config;

import io.devscope.spring.boot.autoconfigure.capture.DefaultDevScopeClient;
import io.devscope.spring.boot.autoconfigure.jdbc.DevScopeJdbcDataSourcePostProcessor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;

import javax.sql.DataSource;

/** Opt-in JDBC statement observation. */
@AutoConfiguration(after = DevScopeAutoConfiguration.class)
@Conditional(DevScopeEnabledCondition.class)
@ConditionalOnClass(DataSource.class)
@ConditionalOnBean(DefaultDevScopeClient.class)
@ConditionalOnProperty(prefix = "devscope.capture.jdbc", name = "enabled", havingValue = "true")
public class DevScopeJdbcAutoConfiguration {
    @Bean
    public static DevScopeJdbcDataSourcePostProcessor devScopeJdbcDataSourcePostProcessor(
        DefaultDevScopeClient client,
        DevScopeProperties properties,
        ConfigurableListableBeanFactory beanFactory
    ) {
        return new DevScopeJdbcDataSourcePostProcessor(client, properties, beanFactory);
    }
}
