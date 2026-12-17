package io.devscope.core.validation;

/**
 * Shared validation helpers protecting against blank values, excessive lengths, and control characters.
 */
public final class ValidationSupport {

    private ValidationSupport() {
    }

    public static boolean containsControlChars(String value) {
        if (value == null) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch == 0x7F || (ch <= 0x1F && ch != '\t' && ch != '\n' && ch != '\r')) {
                return true;
            }
        }
        return false;
    }

    public static boolean containsAnyControlChars(String value) {
        if (value == null) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch <= 0x1F || ch == 0x7F) {
                return true;
            }
        }
        return false;
    }
}
