package io.devscope.spring.boot.autoconfigure.jdbc;

import io.devscope.spring.boot.autoconfigure.capture.DefaultDevScopeClient;
import io.devscope.spring.boot.autoconfigure.config.DevScopeProperties;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;

import javax.sql.DataSource;
import java.util.Set;

/** Wraps eligible DataSources only when JDBC capture is explicitly enabled. */
public final class DevScopeJdbcDataSourcePostProcessor implements BeanPostProcessor {
    private final DefaultDevScopeClient client;
    private final DevScopeProperties properties;
    private final ConfigurableListableBeanFactory beanFactory;

    public DevScopeJdbcDataSourcePostProcessor(DefaultDevScopeClient client, DevScopeProperties properties,
                                               ConfigurableListableBeanFactory beanFactory) {
        this.client = client;
        this.properties = properties;
        this.beanFactory = beanFactory;
    }

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) throws BeansException {
        if (!(bean instanceof DataSource dataSource) || beanName.equals("devScopeJdbcDataSourcePostProcessor")) {
            return bean;
        }
        Set<String> configured = properties.getCapture().getJdbc().getDataSourceBeans();
        if (!configured.isEmpty()) {
            return configured.contains(beanName) ? wrap(dataSource) : bean;
        }
        String[] names = beanFactory.getBeanNamesForType(DataSource.class, true, false);
        if (names.length != 1) {
            throw new IllegalStateException(
                "DevScope JDBC capture requires an explicit data-source-beans allowlist when multiple DataSources exist"
            );
        }
        return wrap(dataSource);
    }

    private DataSource wrap(DataSource dataSource) {
        if (java.lang.reflect.Proxy.isProxyClass(dataSource.getClass())) return dataSource;
        var jdbc = properties.getCapture().getJdbc();
        return DevScopeJdbcProxies.wrapDataSource(dataSource, client, jdbc.getMaxSqlTextLength(),
            jdbc.isCaptureBatchSummary());
    }
}
