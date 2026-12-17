package io.devscope.api;

import org.junit.jupiter.api.Test;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ApiModuleBoundaryTest {

    private static final int JAVA_21_CLASSFILE_MAJOR_VERSION = 65;

    private static final List<String> FORBIDDEN_FRAMEWORK_CLASSES = List.of(
        "org.springframework.boot.SpringApplication",
        "org.springframework.context.ApplicationContext",
        "io.opentelemetry.api.OpenTelemetry",
        "org.apache.kafka.clients.producer.KafkaProducer",
        "io.lettuce.core.RedisClient",
        "org.hibernate.Session",
        "picocli.CommandLine",
        "io.devscope.evidence.model.EvidenceBundle",
        "io.devscope.invariants.engine.InvariantEngine"
    );

    @Test
    void versionConstantsAreDefined() {
        assertThat(DevScopeVersion.MODULE_NAME).isEqualTo("devscope-api");
        assertThat(DevScopeVersion.API_VERSION).isNotBlank();
        assertThat(DevScopeVersion.EVIDENCE_SCHEMA_VERSION).isEqualTo("1");
    }

    @Test
    void compiledBytecodeTargetsJava21() throws IOException {
        try (InputStream stream = DevScopeVersion.class.getResourceAsStream("DevScopeVersion.class");
             DataInputStream data = new DataInputStream(stream)) {
            assertThat(stream).isNotNull();
            int magic = data.readInt();
            int minor = data.readUnsignedShort();
            int major = data.readUnsignedShort();
            assertThat(magic).isEqualTo(0xCAFEBABE);
            assertThat(minor).isZero();
            assertThat(major).isEqualTo(JAVA_21_CLASSFILE_MAJOR_VERSION);
        }
    }

    @Test
    void forbiddenRuntimeDependenciesAreNotOnClasspath() {
        ClassLoader loader = ApiModuleBoundaryTest.class.getClassLoader();
        for (String className : FORBIDDEN_FRAMEWORK_CLASSES) {
            assertThat(isClassPresent(className, loader))
                .as("devscope-api must not depend on %s", className)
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
