package io.devscope.spring.boot.autoconfigure.jdbc;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SqlFingerprintTest {
    @Test
    void removesCommentsStringsNumbersAndNormalizesEquivalentStatements() {
        var first = SqlFingerprint.of(" select * from orders -- secret 123\n where id = 42 and note = 'a''b' ", 4096);
        var second = SqlFingerprint.of("SELECT * FROM orders WHERE id=7 AND note='different'", 4096);
        assertThat(first.available()).isTrue();
        assertThat(first.operation()).isEqualTo("SELECT");
        assertThat(first.fingerprint()).isEqualTo(second.fingerprint());
        assertThat(first.fingerprint()).doesNotContain("secret", "different");
    }

    @Test
    void preservesQuotedIdentifiersButNeverReturnsSql() {
        var result = SqlFingerprint.of("SELECT \"customer-id\" FROM `orders` WHERE \"id\" = 1", 4096);
        assertThat(result.available()).isTrue();
        assertThat(result.operation()).isEqualTo("SELECT");
        assertThat(result.fingerprint()).startsWith("sha256:");
        assertThat(result.fingerprint()).doesNotContain("customer-id", "orders");
    }

    @Test
    void rejectsMalformedOrOversizedSqlWithoutHashingRawText() {
        assertThat(SqlFingerprint.of("SELECT * FROM t WHERE note='unterminated", 4096).available()).isFalse();
        assertThat(SqlFingerprint.of("/* unterminated", 4096).available()).isFalse();
        var oversized = SqlFingerprint.of("SELECT " + "x".repeat(100), 16);
        assertThat(oversized.available()).isFalse();
        assertThat(oversized.fingerprint()).isEqualTo("UNAVAILABLE");
        assertThat(oversized.operation()).isEqualTo("OTHER");
    }
}
