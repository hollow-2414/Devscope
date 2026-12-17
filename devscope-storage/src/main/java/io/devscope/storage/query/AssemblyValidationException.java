package io.devscope.storage.query;

/** Indicates invalid assembly input or an impossible replay-source result. */
public final class AssemblyValidationException extends IllegalArgumentException {
    public AssemblyValidationException(String message) {
        super(message);
    }
}
