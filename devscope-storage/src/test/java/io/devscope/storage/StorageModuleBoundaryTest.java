package io.devscope.storage;

import io.devscope.storage.segment.SegmentWriter;
import org.junit.jupiter.api.Test;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class StorageModuleBoundaryTest {

    private static final int JAVA_21_CLASSFILE_MAJOR_VERSION = 65;

    private static final List<String> FORBIDDEN_FRAMEWORK_CLASSES = List.of(
        "org.springframework.boot.SpringApplication",
        "org.springframework.context.ApplicationContext",
        "io.opentelemetry.api.OpenTelemetry",
        "org.apache.kafka.clients.producer.KafkaProducer",
        "io.lettuce.core.RedisClient",
        "org.hibernate.Session",
        "picocli.CommandLine",
        "org.sqlite.JDBC"
    );

    @Test
    void compiledBytecodeTargetsJava21() throws IOException {
        try (InputStream stream = SegmentWriter.class.getResourceAsStream("SegmentWriter.class");
             DataInputStream data = new DataInputStream(stream)) {
            assertThat(stream).isNotNull();
            assertThat(data.readInt()).isEqualTo(0xCAFEBABE);
            assertThat(data.readUnsignedShort()).isZero();
            assertThat(data.readUnsignedShort()).isEqualTo(JAVA_21_CLASSFILE_MAJOR_VERSION);
        }
    }

    @Test
    void forbiddenInfrastructureDependenciesAreNotOnClasspath() {
        ClassLoader loader = StorageModuleBoundaryTest.class.getClassLoader();
        for (String className : FORBIDDEN_FRAMEWORK_CLASSES) {
            assertThat(isClassPresent(className, loader))
                .as("devscope-storage must not depend on %s", className)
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
