package io.devscope.storage.segment;

import io.devscope.storage.config.PlatformStoragePathProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SegmentWriterLifecycleTest {

    @TempDir
    Path tempDir;

    @Test
    void rejectsAppendAfterSealAndAllowsRepeatedClose() throws Exception {
        PlatformStoragePathProvider paths = new PlatformStoragePathProvider(tempDir);
        paths.ensureDirectories();
        SegmentWriter writer = SegmentWriter.createNew(paths.segmentsDir(), 1L, 1L, 1024);

        writer.seal();
        assertThatThrownBy(() -> writer.appendRecord((byte) 1, new byte[] { 1 }, 1L))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("already sealed");
        writer.close();
        writer.close();
        assertThatThrownBy(() -> writer.appendRecord((byte) 1, new byte[] { 1 }, 1L))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("already closed");
    }
}
