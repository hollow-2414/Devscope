package io.devscope.core.privacy;

import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * Explicit allowlist and default-deny sensitive-key guard for evidence attributes.
 */
public final class AttributeAllowlist {

    private static final Set<String> DEFAULT_DENIED_SUBSTRINGS = Set.of(
        "password",
        "passwd",
        "secret",
        "authorization",
        "cookie",
        "set-cookie",
        "jwt",
        "token",
        "api_key",
        "apikey",
        "credential",
        "card_number",
        "cvv",
        "ssn",
        "sql.bind",
        "request.body",
        "response.body",
        "message.body"
    );

    private final Set<String> allowedKeys;

    public AttributeAllowlist(Set<String> allowedKeys) {
        Objects.requireNonNull(allowedKeys, "allowedKeys must not be null");
        this.allowedKeys = Set.copyOf(allowedKeys);
    }

    public boolean isAllowed(String key) {
        if (key == null || key.isBlank() || isSensitiveKey(key)) {
            return false;
        }
        return allowedKeys.contains(key);
    }

    public static boolean isSensitiveKey(String key) {
        if (key == null) {
            return false;
        }
        String normalized = key.toLowerCase(Locale.ROOT);
        for (String denied : DEFAULT_DENIED_SUBSTRINGS) {
            if (normalized.contains(denied)) {
                return true;
            }
        }
        return false;
    }

    public Set<String> allowedKeys() {
        return allowedKeys;
    }
}
