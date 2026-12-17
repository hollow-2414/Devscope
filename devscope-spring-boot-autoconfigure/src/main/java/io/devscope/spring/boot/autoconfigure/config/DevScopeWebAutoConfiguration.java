package io.devscope.spring.boot.autoconfigure.config;

import io.devscope.core.time.EvidenceClock;
import io.devscope.spring.boot.autoconfigure.capture.DefaultDevScopeClient;
import io.devscope.spring.boot.autoconfigure.http.DevScopeHttpServerFilter;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Auto-configuration for Servlet HTTP server evidence capture.
 */
@AutoConfiguration(after = DevScopeAutoConfiguration.class)
@Conditional(DevScopeEnabledCondition.class)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnClass(OncePerRequestFilter.class)
@ConditionalOnBean(DefaultDevScopeClient.class)
public class DevScopeWebAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public DevScopeHttpServerFilter devScopeHttpServerFilter(
        DefaultDevScopeClient client,
        DevScopeProperties properties,
        EvidenceClock clock
    ) {
        return new DevScopeHttpServerFilter(client, properties, clock);
    }
}
