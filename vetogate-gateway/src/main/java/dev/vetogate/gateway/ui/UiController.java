package dev.vetogate.gateway.ui;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * Angular onay ekranı için SPA yönlendirmesi.
 * <p>
 * Statik dosyalar ({@code js}, {@code css}, {@code ico}) {@code META-INF/resources/approvals}
 * altından Spring'in kaynak işleyicisi tarafından sunulur; istemci yönlendirme yolları
 * {@code index.html}'e iletilir.
 */
@Controller
public class UiController {

    private static final String UUID_SEGMENT =
            "{id:[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}}";

    @GetMapping("/approvals")
    public String redirectRoot() {
        return "redirect:/approvals/";
    }

    @GetMapping({ "/approvals/", "/approvals/login", "/approvals/" + UUID_SEGMENT })
    public String index() {
        return "forward:/approvals/index.html";
    }
}
