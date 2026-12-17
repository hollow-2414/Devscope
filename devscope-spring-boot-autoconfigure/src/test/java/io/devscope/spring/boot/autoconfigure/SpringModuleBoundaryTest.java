package io.devscope.spring.boot.autoconfigure;

import org.junit.jupiter.api.Test;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class SpringModuleBoundaryTest {

    @Test
    void compiledClassesTargetJava21Bytecode() throws IOException {
        Path classesDir = Path.of("target", "classes");
        assertThat(classesDir).exists();

        List<Path> classFiles;
        try (Stream<Path> walk = Files.walk(classesDir)) {
            classFiles = walk.filter(p -> p.toString().endsWith(".class")).toList();
        }
        assertThat(classFiles).isNotEmpty();

        for (Path classFile : classFiles) {
            try (InputStream in = Files.newInputStream(classFile);
                 DataInputStream data = new DataInputStream(in)) {
                int magic = data.readInt();
                assertThat(magic).isEqualTo(0xCAFEBABE);
                data.readUnsignedShort(); // minor
                int major = data.readUnsignedShort();
                assertThat(major).as("classfile %s", classFile).isEqualTo(65);
            }
        }
    }

    @Test
    void pomHasNoForbiddenDependencies() throws IOException {
        String pom = Files.readString(Path.of("pom.xml"));
        assertThat(pom)
            .doesNotContain("opentelemetry-api")
            .doesNotContain("opentelemetry-sdk")
            .doesNotContain("redis")
            .doesNotContain("hibernate")
            .doesNotContain("devscope-cli");
        assertThat(pom).contains("org.springframework.kafka");
    }
}
