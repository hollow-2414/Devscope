package io.devscope.storage.query;

/** Conservative completeness of the evidence that was explicitly requested and replayed. */
public enum AggregateEvidenceCompleteness {
    INCOMPLETE,
    UNKNOWN,
    COMPLETE_FOR_REQUESTED_EVIDENCE
}
