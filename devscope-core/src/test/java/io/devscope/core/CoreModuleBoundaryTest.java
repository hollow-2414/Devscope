package io.devscope.core;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class CoreModuleBoundaryTest {

    private static final List<String> FORBIDDEN_FRAMEWORK_CLASSES = List.of(
        "org.springframework.boot.SpringApplication",
        "org.springframework.context.ApplicationContext",
        "io.opentelemetry.api.OpenTelemetry",
        "org.apache.kafka.clients.producer.KafkaProducer",
        "io.lettuce.core.RedisClient",
        "org.hibernate.Session",
        "picocli.CommandLine"
    );

    @Test
    void coreRuntimeInfoLinksToApiVersion() {
        assertThat(CoreRuntimeInfo.MODULE_NAME).isEqualTo("devscope-core");
        assertThat(CoreRuntimeInfo.apiVersion()).isNotBlank();
        assertThat(Integer.parseInt(CoreRuntimeInfo.javaSpecificationVersion())).isGreaterThanOrEqualTo(21);
    }

    @Test
    void forbiddenRuntimeDependenciesAreNotOnClasspath() {
        ClassLoader loader = CoreModuleBoundaryTest.class.getClassLoader();
        for (String className : FORBIDDEN_FRAMEWORK_CLASSES) {
            assertThat(isClassPresent(className, loader))
                .as("devscope-core must not depend on %s", className)
                .isFalse();
        }
    }

    private static boolean isClassPresent(String className, ClassLoader loader) {
        try {
            Class.forName(className, false, loader);
            return true;
        } catch (ClassNotFoundException ignored) {
            return false;
        }
    }
}
