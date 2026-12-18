package dev.vetogate.gateway.policy;

/** Policy evaluation engine ({@code vetogate.policy.engine}). */
public enum PolicyEngineType {
    /** Built-in YAML policy engine ({@link PolicyEngine}). */
    YAML,
    /** Open Policy Agent (OPA) REST Data API adapter ({@link OpaPolicyDecider}). */
    OPA
}
