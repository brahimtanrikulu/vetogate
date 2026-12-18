package dev.vetogate.gateway.policy;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Policy and schema pinning settings ({@code vetogate.policy}).
 *
 * @param location    Spring {@code Resource} location of the policy YAML file ({@code classpath:...} or {@code file:...})
 * @param onPinChange action to take when a tool schema changes ({@code block} or {@code high})
 */
@ConfigurationProperties("vetogate.policy")
public record PolicyProperties(
        String location,
        @DefaultValue("block") PinChangeAction onPinChange) {

    public PolicyProperties {
        onPinChange = onPinChange == null ? PinChangeAction.BLOCK : onPinChange;
    }
}
