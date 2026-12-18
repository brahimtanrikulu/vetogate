package dev.vetogate.gateway.tenancy;

import java.util.Objects;

import dev.vetogate.gateway.upstream.UpstreamProperties;

import org.springframework.stereotype.Component;

/**
 * Validates multi-tenant configuration against configured upstreams at startup (fail-closed).
 */
@Component
public class TenancyValidator {

    public TenancyValidator(TenancyProperties tenancyProperties, UpstreamProperties upstreamProperties) {
        Objects.requireNonNull(tenancyProperties, "tenancyProperties");
        Objects.requireNonNull(upstreamProperties, "upstreamProperties");
        if (tenancyProperties.enabled()) {
            tenancyProperties.validateUpstreams(upstreamProperties.upstreams().keySet());
        }
    }
}
