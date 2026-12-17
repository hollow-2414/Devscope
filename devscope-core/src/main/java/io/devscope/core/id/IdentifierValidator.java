package io.devscope.core.id;

/**
 * Validates W3C trace/span identifiers and bounded correlation identifiers.
 */
public final class IdentifierValidator {

    private static final int TRACE_ID_HEX_LENGTH = 32;
    private static final int SPAN_ID_HEX_LENGTH = 16;

    private IdentifierValidator() {
    }

    public static boolean isValidTraceId(String value) {
        return isValidLowercaseHexNonZero(value, TRACE_ID_HEX_LENGTH);
    }

    public static boolean isValidSpanId(String value) {
        return isValidLowercaseHexNonZero(value, SPAN_ID_HEX_LENGTH);
    }

    public static boolean isValidSafeIdentifier(String value, int maxLength) {
        if (value == null || value.isBlank() || value.length() > maxLength) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch <= 0x1F || ch == 0x7F || Character.isWhitespace(ch)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isValidLowercaseHexNonZero(String value, int expectedLength) {
        if (value == null || value.length() != expectedLength) {
            return false;
        }
        boolean anyNonZero = false;
        for (int i = 0; i < expectedLength; i++) {
            char ch = value.charAt(i);
            boolean hexDigit = (ch >= '0' && ch <= '9') || (ch >= 'a' && ch <= 'f');
            if (!hexDigit) {
                return false;
            }
            if (ch != '0') {
                anyNonZero = true;
            }
        }
        return anyNonZero;
    }
}
