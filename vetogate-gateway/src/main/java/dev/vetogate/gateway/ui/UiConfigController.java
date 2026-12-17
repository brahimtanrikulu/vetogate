package dev.vetogate.gateway.ui;

import dev.vetogate.gateway.security.AgentIdentityProperties;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Onay ekranının başlangıç yapılandırmasını döner ({@code GET /api/ui/config}). */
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

    /** Onay ekranına dönen genel yapılandırma bilgisi. */
    public record UiConfig(boolean devLogin) {
    }
}
