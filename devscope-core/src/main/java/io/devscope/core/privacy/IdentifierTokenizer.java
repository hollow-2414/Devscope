package io.devscope.core.privacy;

/**
 * Converts raw identifiers into pseudonymous tokens so correlation is preserved without
 * exposing raw customer or domain identifiers.
 */
public interface IdentifierTokenizer {

    String tokenize(String rawIdentifier);
}
