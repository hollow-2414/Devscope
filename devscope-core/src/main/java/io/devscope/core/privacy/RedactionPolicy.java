package io.devscope.core.privacy;

/**
 * Policy interface governing attribute filtering, length bounding, and identifier tokenization.
 */
public interface RedactionPolicy {

    RedactionOutcome evaluateAttribute(String key, String rawValue);

    record RedactionOutcome(RedactionAction action, String value) {
    }
}
