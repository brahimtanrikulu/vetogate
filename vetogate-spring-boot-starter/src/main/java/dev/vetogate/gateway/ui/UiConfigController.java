package dev.vetogate.gateway.ui;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.vetogate.gateway.security.AgentIdentityProperties;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Returns startup configuration for the approval UI ({@code GET /api/ui/config}). */
@RestController
@RequestMapping("/api/ui/config")
public class UiConfigController {

    private final boolean devLogin;

    private final OidcConfig oidc;

    public UiConfigController(AgentIdentityProperties identityProperties, UiProperties uiProperties) {
        this.devLogin = identityProperties.isDevLoginEnabled();
        this.oidc = uiProperties.oidcEnabled()
                ? new OidcConfig(
                        uiProperties.oidc().normalizedIssuer(),
                        uiProperties.oidc().clientId(),
                        uiProperties.oidc().scope())
                : null;
    }

    @GetMapping
    public UiConfig config() {
        return new UiConfig(devLogin, oidc);
    }

    /**
     * Public configuration exposed to the approval UI.
     *
     * @param devLogin whether local HS256 dev login ({@code POST /api/dev/token}) is enabled
     * @param oidc     OIDC sign-in configuration, or {@code null} when OIDC is not configured
     */
    public record UiConfig(
            boolean devLogin,
            @JsonInclude(JsonInclude.Include.ALWAYS) OidcConfig oidc) {
    }

    /**
     * Public OIDC client configuration exposed to the approval UI for Authorization Code + PKCE sign-in.
     *
     * @param issuer   OIDC issuer base URL without a trailing slash
     * @param clientId OAuth 2.0 public client ID
     * @param scope    space-separated OAuth 2.0 scopes to request
     */
    public record OidcConfig(String issuer, String clientId, String scope) {
    }
}
