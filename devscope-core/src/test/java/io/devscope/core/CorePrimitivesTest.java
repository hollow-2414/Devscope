package io.devscope.core;

import io.devscope.api.evidence.ClockSource;
import io.devscope.core.id.IdentifierValidator;
import io.devscope.core.id.UuidIdGenerator;
import io.devscope.core.privacy.AttributeAllowlist;
import io.devscope.core.privacy.DefaultRedactionPolicy;
import io.devscope.core.privacy.HmacIdentifierTokenizer;
import io.devscope.core.privacy.RedactionAction;
import io.devscope.core.privacy.RedactionPolicy;
import io.devscope.core.time.FixedEvidenceClock;
import io.devscope.core.time.SystemEvidenceClock;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CorePrimitivesTest {

    @Test
    void fixedClockAdvancesDeterministically() {
        Instant start = Instant.parse("2026-12-09T10:00:00Z");
        FixedEvidenceClock clock = new FixedEvidenceClock(start);

        assertThat(clock.now()).isEqualTo(start);
        assertThat(clock.monotonicTimeNanos()).isZero();
        assertThat(clock.clockSource()).isEqualTo(ClockSource.MONOTONIC_DERIVED);

        clock.advance(Duration.ofMillis(250));
        assertThat(clock.now()).isEqualTo(start.plusMillis(250));
        assertThat(clock.monotonicTimeNanos()).isEqualTo(250_000_000L);

        assertThatThrownBy(() -> clock.advance(Duration.ofMillis(-1)))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void systemClockProvidesValidTimestamps() {
        SystemEvidenceClock clock = new SystemEvidenceClock();
        assertThat(clock.now()).isNotNull();
        assertThat(clock.monotonicTimeNanos()).isGreaterThanOrEqualTo(0L);
        assertThat(clock.clockSource()).isEqualTo(ClockSource.SYSTEM);
    }

    @Test
    void uuidGeneratorAndIdentifierValidatorHandleValidAndInvalidIds() {
        UuidIdGenerator generator = new UuidIdGenerator();
        String id1 = generator.newEventId();
        String id2 = generator.newEventId();
        assertThat(id1).isNotEqualTo(id2);
        assertThat(IdentifierValidator.isValidSafeIdentifier(id1, 128)).isTrue();

        assertThat(IdentifierValidator.isValidTraceId("0123456789abcdef0123456789abcdef")).isTrue();
        assertThat(IdentifierValidator.isValidTraceId("00000000000000000000000000000000")).isFalse();
        assertThat(IdentifierValidator.isValidTraceId("0123456789ABCDEF0123456789ABCDEF")).isFalse();
        assertThat(IdentifierValidator.isValidTraceId("short")).isFalse();

        assertThat(IdentifierValidator.isValidSpanId("0123456789abcdef")).isTrue();
        assertThat(IdentifierValidator.isValidSpanId("0000000000000000")).isFalse();
        assertThat(IdentifierValidator.isValidSpanId("bad-span-id")).isFalse();

        assertThat(IdentifierValidator.isValidSafeIdentifier("id with space", 128)).isFalse();
        assertThat(IdentifierValidator.isValidSafeIdentifier("id\nnewline", 128)).isFalse();
    }

    @Test
    void hmacTokenizerRequiresStrongKeyAndProducesDeterministicTokens() {
        assertThatThrownBy(() -> new HmacIdentifierTokenizer("too-short".getBytes(StandardCharsets.UTF_8)))
            .isInstanceOf(IllegalArgumentException.class);

        byte[] key = "0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8);
        HmacIdentifierTokenizer tokenizer = new HmacIdentifierTokenizer(key);

        assertThat(HmacIdentifierTokenizer.MIN_KEY_BYTES).isEqualTo(16);
        assertThat(HmacIdentifierTokenizer.RECOMMENDED_KEY_BYTES).isEqualTo(32);

        String tokenA = tokenizer.tokenize("entity-42");
        String tokenB = tokenizer.tokenize("entity-42");
        String tokenC = tokenizer.tokenize("entity-43");

        assertThat(tokenA).startsWith("hmac:").isEqualTo(tokenB).isNotEqualTo(tokenC);
        assertThat(tokenizer.toString()).contains("[REDACTED]").doesNotContain("0123456789abcdef");
    }

    @Test
    void redactionPolicyEnforcesAllowlistSensitiveKeyDenyTruncationAndTokenization() {
        AttributeAllowlist allowlist = new AttributeAllowlist(Set.of(
            "http.method",
            "user.password", // even if mistakenly allowlisted, sensitive key guard blocks it
            "entity.key",
            "note"
        ));
        byte[] key = "0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8);
        RedactionPolicy policy = new DefaultRedactionPolicy(
            allowlist,
            Set.of("entity.key"),
            new HmacIdentifierTokenizer(key),
            10
        );

        assertThat(policy.evaluateAttribute("http.method", "POST"))
            .isEqualTo(new RedactionPolicy.RedactionOutcome(RedactionAction.KEPT, "POST"));
        assertThat(policy.evaluateAttribute("user.password", "s3cr3t").action())
            .isEqualTo(RedactionAction.REDACTED_SENSITIVE_KEY);
        assertThat(policy.evaluateAttribute("authorization", "Bearer xyz").action())
            .isEqualTo(RedactionAction.REDACTED_SENSITIVE_KEY);
        assertThat(policy.evaluateAttribute("unlisted.attr", "abc").action())
            .isEqualTo(RedactionAction.DROPPED_NOT_ALLOWLISTED);
        assertThat(policy.evaluateAttribute("note", "1234567890abcdef"))
            .isEqualTo(new RedactionPolicy.RedactionOutcome(RedactionAction.TRUNCATED, "1234567890"));

        RedactionPolicy.RedactionOutcome tokenized = policy.evaluateAttribute("entity.key", "cust-99");
        assertThat(tokenized.action()).isEqualTo(RedactionAction.TOKENIZED);
        assertThat(tokenized.value()).startsWith("hmac:");
    }
}
