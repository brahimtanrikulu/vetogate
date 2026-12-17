package dev.vetogate.gateway.policy;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Politika ve schema pinning ayarları ({@code vetogate.policy}).
 *
 * @param location    policy YAML dosyasının Spring {@code Resource} konumu ({@code classpath:...} ya da {@code file:...})
 * @param onPinChange araç şeması değiştiğinde yapılacak işlem ({@code block} ya da {@code high})
 */
@ConfigurationProperties("vetogate.policy")
public record PolicyProperties(
        String location,
        @DefaultValue("block") PinChangeAction onPinChange) {

    public PolicyProperties {
        onPinChange = onPinChange == null ? PinChangeAction.BLOCK : onPinChange;
    }
}
