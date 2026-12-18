package dev.vetogate.gateway.tenancy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import dev.vetogate.gateway.budget.BudgetProperties;
import dev.vetogate.gateway.upstream.UpstreamProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

/** Unit tests for {@link TenancyProperties} binding and startup validation. */
class TenancyPropertiesTest {

    @Test
    void defaultsAreDisabledWithTenantClaimAndEmptyTenants() {
        TenancyProperties bound = new Binder(new MapConfigurationPropertySource(Map.of()))
                .bindOrCreate("vetogate.tenancy", TenancyProperties.class);

        assertThat(bound.enabled()).isFalse();
        assertThat(bound.claim()).isEqualTo("tenant");
        assertThat(bound.tenants()).isEmpty();
        assertThat(bound.allowsUpstream(null, "payments")).isTrue();
    }

    @Test
    void bindsValidTenantsAndResolvesBudgetOverrides() {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("vetogate.tenancy.enabled", "true");
        props.put("vetogate.tenancy.claim", "org_id");
        props.put("vetogate.tenancy.tenants.acme.policy-location", "classpath:policy-tenant-acme.yml");
        props.put("vetogate.tenancy.tenants.acme.upstreams[0]", "payments");
        props.put("vetogate.tenancy.tenants.acme.budget.session.calls", "15");
        props.put("vetogate.tenancy.tenants.globex.upstreams[0]", "db");

        TenancyProperties bound = new Binder(new MapConfigurationPropertySource(props))
                .bindOrCreate("vetogate.tenancy", TenancyProperties.class);

        assertThat(bound.enabled()).isTrue();
        assertThat(bound.claim()).isEqualTo("org_id");
        assertThat(bound.tenants()).containsOnlyKeys("acme", "globex");

        TenancyProperties.Tenant acme = bound.tenant("acme").orElseThrow();
        assertThat(acme.policyLocation()).isEqualTo("classpath:policy-tenant-acme.yml");
        assertThat(acme.upstreams()).containsExactly("payments");
        assertThat(bound.allowsUpstream("acme", "payments")).isTrue();
        assertThat(bound.allowsUpstream("acme", "db")).isFalse();

        BudgetProperties.Limits global = BudgetProperties.Limits.defaults();
        BudgetProperties.Limits acmeLimits = bound.resolveLimits("acme", global);
        assertThat(acmeLimits.session().calls()).isEqualTo(15);
        assertThat(acmeLimits.agent()).isEqualTo(global.agent());
        assertThat(acmeLimits.user()).isEqualTo(global.user());

        TenancyProperties.Tenant globex = bound.tenant("globex").orElseThrow();
        assertThat(globex.policyLocation()).isNull();
        assertThat(globex.upstreams()).containsExactly("db");
        assertThat(bound.resolveLimits("globex", global)).isEqualTo(global);

        assertThatCode(() -> bound.validateUpstreams(Set.of("payments", "db"))).doesNotThrowAnyException();
    }

    @Test
    void enabledWithoutTenantsFails() {
        assertThatThrownBy(() -> new TenancyProperties(true, "tenant", Map.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("vetogate.tenancy.tenants");

        Binder binder = new Binder(new MapConfigurationPropertySource(Map.of("vetogate.tenancy.enabled", "true")));
        assertThatThrownBy(() -> binder.bindOrCreate("vetogate.tenancy", TenancyProperties.class))
                .isInstanceOf(BindException.class)
                .hasRootCauseInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            " ",
            "-acme",
            "Acme",
            "acme_corp",
            "acme.corp",
            "acme:1",
            "acme/1",
            "a123456789012345678901234567890123456789012345678901234567890123"
    })
    void invalidTenantIdsFail(String invalidId) {
        Map<String, TenancyProperties.Tenant> tenants = Map.of(
                invalidId, new TenancyProperties.Tenant(null, List.of(), null));

        assertThatThrownBy(() -> new TenancyProperties(true, "tenant", tenants))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Invalid tenant ID");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "a",
            "0",
            "acme",
            "team-42",
            "0-tenant-id-with-hyphens-and-digits-123456789012345678901234567"
    })
    void validTenantIdsSucceed(String validId) {
        Map<String, TenancyProperties.Tenant> tenants = Map.of(
                validId, new TenancyProperties.Tenant(null, List.of(), null));

        TenancyProperties properties = new TenancyProperties(true, "tenant", tenants);
        assertThat(properties.isKnownTenant(validId)).isTrue();
    }

    @Test
    void unknownUpstreamNameFailsValidation() {
        TenancyProperties properties = new TenancyProperties(
                true,
                "tenant",
                Map.of("acme", new TenancyProperties.Tenant(null, List.of("payments", "missing-upstream"), null)));

        assertThatThrownBy(() -> properties.validateUpstreams(Set.of("payments", "db")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("acme")
                .hasMessageContaining("missing-upstream");

        UpstreamProperties upstreamProperties = new UpstreamProperties(Map.of(
                "payments", new UpstreamProperties.Upstream(URI.create("http://localhost:8081/mcp"), null, List.of(), Map.of())));
        assertThatThrownBy(() -> new TenancyValidator(properties, upstreamProperties))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("missing-upstream");
    }

    @Test
    void validatorIgnoresUnknownUpstreamsWhenTenancyIsDisabled() {
        TenancyProperties disabled = new TenancyProperties(
                false,
                "tenant",
                Map.of("acme", new TenancyProperties.Tenant(null, List.of("missing-upstream"), null)));
        UpstreamProperties emptyUpstreams = new UpstreamProperties(Map.of());

        assertThatCode(() -> new TenancyValidator(disabled, emptyUpstreams)).doesNotThrowAnyException();
    }

    @Test
    void blankClaimFails() {
        assertThatThrownBy(() -> new TenancyProperties(false, "   ", Map.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("vetogate.tenancy.claim");
    }

    @Test
    void budgetOverrideAppliesPerScopeDurationAndTokensToo() {
        BudgetProperties.Limits global = new BudgetProperties.Limits(
                new BudgetProperties.ScopeLimits(100, Duration.ofSeconds(30), 10_000),
                new BudgetProperties.ScopeLimits(1000, Duration.ofMinutes(5), 50_000),
                new BudgetProperties.ScopeLimits(500, Duration.ZERO, 0));
        TenancyProperties.BudgetOverride override = new TenancyProperties.BudgetOverride(
                null,
                new BudgetProperties.ScopeLimits(25, Duration.ofSeconds(10), 1000),
                null);

        BudgetProperties.Limits resolved = override.resolve(global);
        assertThat(resolved.session()).isEqualTo(global.session());
        assertThat(resolved.agent().calls()).isEqualTo(25);
        assertThat(resolved.agent().duration()).isEqualTo(Duration.ofSeconds(10));
        assertThat(resolved.agent().tokens()).isEqualTo(1000);
        assertThat(resolved.user()).isEqualTo(global.user());
    }
}
