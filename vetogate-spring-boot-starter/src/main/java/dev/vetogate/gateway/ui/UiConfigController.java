package dev.vetogate.gateway.ui;

import dev.vetogate.gateway.security.AgentIdentityProperties;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Returns startup configuration for the approval UI ({@code GET /api/ui/config}). */
@RestController
@RequestMapping("/api/ui/config")
public class UiConfigController {

    private final boolean devLogin;

    public UiConfigController(AgentIdentityProperties properties) {
        this.devLogin = properties.isDevLoginEnabled();
    }

    @GetMapping
    public UiConfig config() {
        return new UiConfig(devLogin);
    }

    /** Public configuration exposed to the approval UI. */
    public record UiConfig(boolean devLogin) {
    }
}
