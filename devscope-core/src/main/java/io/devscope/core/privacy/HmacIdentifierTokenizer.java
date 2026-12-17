package io.devscope.core.privacy;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.HexFormat;
import java.util.Objects;

/**
 * Keyed HMAC-SHA256 {@link IdentifierTokenizer}. Rejects weak/empty keys (&lt; 16 bytes) and
 * never falls back to unsalted hashing. A 32-byte cryptographically random key
 * ({@link #RECOMMENDED_KEY_BYTES}) is recommended for HMAC-SHA256 usage. Thread-safe.
 */
public final class HmacIdentifierTokenizer implements IdentifierTokenizer {

    private static final String HMAC_ALGORITHM = "HmacSHA256";
    public static final int MIN_KEY_BYTES = 16;
    public static final int RECOMMENDED_KEY_BYTES = 32;
    private static final int TOKEN_HEX_CHARS = 32;

    private final byte[] keyBytes;

    public HmacIdentifierTokenizer(byte[] keyBytes) {
        Objects.requireNonNull(keyBytes, "keyBytes must not be null");
        if (keyBytes.length < MIN_KEY_BYTES) {
            throw new IllegalArgumentException(
                "HMAC key must be at least " + MIN_KEY_BYTES + " bytes (" + RECOMMENDED_KEY_BYTES + " bytes recommended)"
            );
        }
        this.keyBytes = keyBytes.clone();
    }

    @Override
    public String toString() {
        return "HmacIdentifierTokenizer[algorithm=" + HMAC_ALGORITHM + ", key=[REDACTED]]";
    }

    @Override
    public String tokenize(String rawIdentifier) {
        if (rawIdentifier == null || rawIdentifier.isBlank()) {
            throw new IllegalArgumentException("rawIdentifier must not be blank");
        }
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(new SecretKeySpec(keyBytes, HMAC_ALGORITHM));
            byte[] digest = mac.doFinal(rawIdentifier.getBytes(StandardCharsets.UTF_8));
            String hex = HexFormat.of().formatHex(digest);
            return "hmac:" + hex.substring(0, TOKEN_HEX_CHARS);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Failed to initialize HmacSHA256 tokenizer", e);
        }
    }
}
