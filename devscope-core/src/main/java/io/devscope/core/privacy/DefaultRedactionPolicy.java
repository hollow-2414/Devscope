package io.devscope.core.privacy;

import java.util.Objects;
import java.util.Set;

/**
 * Default-deny {@link RedactionPolicy} enforcing explicit allowlists, sensitive-key blocking,
 * optional identifier tokenization, and maximum string length clamping.
 */
public final class DefaultRedactionPolicy implements RedactionPolicy {

    public static final String REDACTED_MARKER = "[REDACTED]";

    private final AttributeAllowlist allowlist;
    private final Set<String> tokenizedKeys;
    private final IdentifierTokenizer tokenizer;
    private final int maxValueLength;

    public DefaultRedactionPolicy(
        AttributeAllowlist allowlist,
        Set<String> tokenizedKeys,
        IdentifierTokenizer tokenizer,
        int maxValueLength
    ) {
        this.allowlist = Objects.requireNonNull(allowlist, "allowlist must not be null");
        this.tokenizedKeys = Set.copyOf(Objects.requireNonNull(tokenizedKeys, "tokenizedKeys must not be null"));
        this.tokenizer = tokenizer;
        if (maxValueLength <= 0) {
            throw new IllegalArgumentException("maxValueLength must be > 0");
        }
        if (!this.tokenizedKeys.isEmpty() && this.tokenizer == null) {
            throw new IllegalArgumentException("tokenizer must be provided when tokenizedKeys is non-empty");
        }
        this.maxValueLength = maxValueLength;
    }

    @Override
    public RedactionOutcome evaluateAttribute(String key, String rawValue) {
        if (key == null || key.isBlank() || AttributeAllowlist.isSensitiveKey(key)) {
            return new RedactionOutcome(RedactionAction.REDACTED_SENSITIVE_KEY, REDACTED_MARKER);
        }
        if (!allowlist.isAllowed(key)) {
            return new RedactionOutcome(RedactionAction.DROPPED_NOT_ALLOWLISTED, null);
        }
        if (rawValue == null) {
            return new RedactionOutcome(RedactionAction.DROPPED_NOT_ALLOWLISTED, null);
        }
        if (tokenizedKeys.contains(key)) {
            if (rawValue.isBlank()) {
                return new RedactionOutcome(RedactionAction.DROPPED_NOT_ALLOWLISTED, null);
            }
            return new RedactionOutcome(RedactionAction.TOKENIZED, tokenizer.tokenize(rawValue));
        }
        if (rawValue.length() > maxValueLength) {
            return new RedactionOutcome(RedactionAction.TRUNCATED, rawValue.substring(0, maxValueLength));
        }
        return new RedactionOutcome(RedactionAction.KEPT, rawValue);
    }
}
