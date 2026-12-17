package dev.vetogate.gateway.policy;

/** Schema pin uyuşmazlığında uygulanacak davranış ({@code vetogate.policy.on-pin-change}). */
public enum PinChangeAction {
    /** Değişen araç katalogdan çıkarılır; listelenmez ve çağrılamaz. */
    BLOCK,
    /** Değişen araç katalogda kalır ama pin taban riski {@link Risk#HIGH} olur. */
    HIGH
}
