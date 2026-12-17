package io.devscope.core.validation;

import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * Runtime exception raised when evidence validation or canonical decoding fails.
 */
public class ValidationException extends RuntimeException {

    private final List<ValidationIssue> issues;

    public ValidationException(ValidationIssue issue) {
        this(List.of(Objects.requireNonNull(issue, "issue must not be null")));
    }

    public ValidationException(List<ValidationIssue> issues) {
        super(formatMessage(issues));
        this.issues = List.copyOf(issues);
    }

    public ValidationException(ValidationIssue issue, Throwable cause) {
        super(formatMessage(List.of(Objects.requireNonNull(issue, "issue must not be null"))), cause);
        this.issues = List.of(issue);
    }

    public List<ValidationIssue> issues() {
        return issues;
    }

    private static String formatMessage(List<ValidationIssue> issues) {
        Objects.requireNonNull(issues, "issues must not be null");
        if (issues.isEmpty()) {
            throw new IllegalArgumentException("issues must not be empty");
        }
        return issues.stream()
            .map(i -> i.code() + " [" + i.field() + "]: " + i.message())
            .collect(Collectors.joining("; "));
    }
}
