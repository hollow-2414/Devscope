package io.devscope.spring.boot.autoconfigure;

import io.devscope.spring.boot.autoconfigure.config.DevScopeAopAndAsyncAutoConfiguration;
import io.devscope.spring.boot.autoconfigure.config.DevScopeAutoConfiguration;
import io.devscope.spring.boot.autoconfigure.config.DevScopeTransactionAutoConfiguration;
import io.devscope.spring.boot.autoconfigure.config.DevScopeWebAutoConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.autoconfigure.AutoConfigurations;

import java.nio.file.Files;

import static org.assertj.core.api.Assertions.assertThat;

class MinimalClasspathAutoConfigurationTest {

    @Test
    void activeCaptureStartsWithoutOptionalWebOrTransactionApis() throws Exception {
        var directory = Files.createTempDirectory("devscope-minimal-classpath");
        new ApplicationContextRunner()
            .withClassLoader(new FilteredClassLoader("org.springframework.web", "org.springframework.transaction"))
            .withConfiguration(AutoConfigurations.of(
                DevScopeAutoConfiguration.class,
                DevScopeWebAutoConfiguration.class,
                DevScopeTransactionAutoConfiguration.class,
                DevScopeAopAndAsyncAutoConfiguration.class))
            .withPropertyValues(
                "devscope.enabled=true",
                "devscope.storage.directory=" + directory)
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).hasSingleBean(io.devscope.api.capture.DevScopeClient.class);
            });
    }
}
