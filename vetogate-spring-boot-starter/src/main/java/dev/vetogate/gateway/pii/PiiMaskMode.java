package dev.vetogate.gateway.pii;

/**
 * Masking strategy for detected PII spans.
 */
public enum PiiMaskMode {

    /** Keeps a non-identifying hint (for example, the email domain or the last four card digits). */
    PARTIAL,

    /** Replaces the entire matched span with {@code [REDACTED:<type>]}. */
    FULL
}
