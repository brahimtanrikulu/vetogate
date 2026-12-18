package dev.vetogate.gateway.ui;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * SPA route forwarding for the Angular approvals UI.
 * <p>
 * Static assets ({@code js}, {@code css}, {@code ico}) are served by Spring's resource handler
 * from {@code META-INF/resources/approvals}; explicitly allow-listed client-side routes
 * ({@code /approvals/}, {@code /approvals/login}, {@code /approvals/callback},
 * {@code /approvals/audit}, and {@code /approvals/{uuid}}) are forwarded to {@code index.html}.
 */
@Controller
public class UiController {

    private static final String UUID_SEGMENT =
            "{id:[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}}";

    @GetMapping("/approvals")
    public String redirectRoot() {
        return "redirect:/approvals/";
    }

    @GetMapping({
            "/approvals/",
            "/approvals/login",
            "/approvals/callback",
            "/approvals/audit",
            "/approvals/" + UUID_SEGMENT
    })
    public String index() {
        return "forward:/approvals/index.html";
    }
}
