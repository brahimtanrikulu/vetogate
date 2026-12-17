package dev.vetogate.gateway.policy;

import java.util.Objects;

/**
 * Bir araç çağrısının risk düzeyi.
 * <ul>
 * <li>{@link #LOW}: doğrudan iletilir.</li>
 * <li>{@link #MEDIUM}: uyarı loguyla iletilir.</li>
 * <li>{@link #HIGH}: insan onayı gerektirir (onay akışı yoksa fail-closed reddedilir).</li>
 * </ul>
 */
public enum Risk {
    LOW,
    MEDIUM,
    HIGH;

    /** İki risk düzeyinden daha yüksek olanını döner. */
    public static Risk max(Risk a, Risk b) {
        Objects.requireNonNull(a, "a");
        Objects.requireNonNull(b, "b");
        return a.ordinal() >= b.ordinal() ? a : b;
    }
}
