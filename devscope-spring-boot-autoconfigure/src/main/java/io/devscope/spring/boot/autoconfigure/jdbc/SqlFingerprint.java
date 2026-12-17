package io.devscope.spring.boot.autoconfigure.jdbc;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** Bounded, fingerprint-only SQL normalization. Raw SQL is never returned. */
final class SqlFingerprint {
    private SqlFingerprint() { }

    static Result of(String sql, int maxLength) {
        if (sql == null || sql.isBlank() || maxLength <= 0 || sql.length() > maxLength) {
            return Result.unavailable();
        }
        StringBuilder normalized = new StringBuilder(sql.length());
        boolean whitespace = false;
        String operation = "OTHER";
        int i = 0;
        try {
            while (i < sql.length()) {
                char c = sql.charAt(i);
                if (Character.isWhitespace(c)) {
                    whitespace = true;
                    i++;
                    continue;
                }
                if (c == '-' && i + 1 < sql.length() && sql.charAt(i + 1) == '-') {
                    i += 2;
                    while (i < sql.length() && sql.charAt(i) != '\n' && sql.charAt(i) != '\r') i++;
                    whitespace = true;
                    continue;
                }
                if (c == '/' && i + 1 < sql.length() && sql.charAt(i + 1) == '*') {
                    int end = sql.indexOf("*/", i + 2);
                    if (end < 0) return Result.unavailable();
                    i = end + 2;
                    whitespace = true;
                    continue;
                }
                if (c == '\'' ) {
                    i = skipQuoted(sql, i, '\'');
                    appendToken(normalized, "?", whitespace);
                    whitespace = false;
                    continue;
                }
                if (c == '"' || c == '`') {
                    char quote = c;
                    int start = i++;
                    while (i < sql.length()) {
                        char q = sql.charAt(i++);
                        if (q == quote) {
                            if (i < sql.length() && sql.charAt(i) == quote) { i++; continue; }
                            break;
                        }
                    }
                    if (i > sql.length() || sql.charAt(i - 1) != quote) return Result.unavailable();
                    appendToken(normalized, sql.substring(start, i), whitespace);
                    whitespace = false;
                    continue;
                }
                if (Character.isDigit(c) || (c == '-' && i + 1 < sql.length() && Character.isDigit(sql.charAt(i + 1)))) {
                    int start = i++;
                    while (i < sql.length() && (Character.isDigit(sql.charAt(i)) || ".xXaAbBcCdDeEfF+_-".indexOf(sql.charAt(i)) >= 0)) i++;
                    appendToken(normalized, "?", whitespace);
                    whitespace = false;
                    continue;
                }
                if (Character.isLetter(c)) {
                    int start = i++;
                    while (i < sql.length() && (Character.isLetterOrDigit(sql.charAt(i)) || sql.charAt(i) == '_')) i++;
                    String word = sql.substring(start, i);
                    if (normalized.length() == 0) operation = classify(word);
                    appendToken(normalized, word.toUpperCase(java.util.Locale.ROOT), whitespace);
                    whitespace = false;
                    continue;
                }
                appendToken(normalized, String.valueOf(c), whitespace);
                whitespace = false;
                i++;
            }
        } catch (RuntimeException ex) {
            return Result.unavailable();
        }
        if (normalized.isEmpty()) return Result.unavailable();
        String canonical = normalized.toString().replaceAll("\\s*([=(),])\\s*", "$1");
        return new Result("sha256:" + sha256(canonical), operation, true);
    }

    private static int skipQuoted(String sql, int start, char quote) {
        int i = start + 1;
        while (i < sql.length()) {
            char c = sql.charAt(i++);
            if (c == '\\' && i < sql.length()) { i++; continue; }
            if (c == quote) {
                if (i < sql.length() && sql.charAt(i) == quote) { i++; continue; }
                return i;
            }
        }
        throw new IllegalArgumentException("unterminated SQL literal");
    }

    private static void appendToken(StringBuilder out, String token, boolean whitespace) {
        if (whitespace && out.length() > 0 && out.charAt(out.length() - 1) != ' ') out.append(' ');
        out.append(token);
    }

    private static String classify(String word) {
        return switch (word.toUpperCase(java.util.Locale.ROOT)) {
            case "SELECT" -> "SELECT";
            case "INSERT" -> "INSERT";
            case "UPDATE" -> "UPDATE";
            case "DELETE" -> "DELETE";
            case "CALL" -> "CALL";
            default -> "OTHER";
        };
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    record Result(String fingerprint, String operation, boolean available) {
        static Result unavailable() { return new Result("UNAVAILABLE", "OTHER", false); }
    }
}
