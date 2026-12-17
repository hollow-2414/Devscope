package io.devscope.storage.query;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class EvidenceQueryServiceRowNativeTest {

    @Test
    void productionQueryPathUsesRowApisInsteadOfCompatibilityMaterialization() throws Exception {
        Path modulePath = Path.of("src/main/java/io/devscope/storage/query/EvidenceQueryService.java");
        if (!Files.exists(modulePath)) {
            modulePath = Path.of("devscope-storage/src/main/java/io/devscope/storage/query/EvidenceQueryService.java");
        }
        String source = Files.readString(modulePath);

        assertThat(source).contains("rowsForBundleId", "rowsForTraceId", "orderedRowIds", "lastOrderedRowId");
        assertThat(source).doesNotContain(
            "snap.byBundleId()",
            "snap.byTraceId()",
            "snap.byTransactionId()",
            "snap.byCorrelationId()",
            "snap.byEntityId()",
            "snap.orderedEntries()"
        );
    }
}
