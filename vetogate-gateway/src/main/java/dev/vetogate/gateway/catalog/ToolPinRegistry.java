package dev.vetogate.gateway.catalog;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.vetogate.gateway.policy.PolicyEngine;
import io.modelcontextprotocol.modern.McpSchema;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Upstream araç tanımlarının SHA-256 parmak izlerini (schema pinning) izler.
 * <p>
 * Beklenen parmak izi politika dosyasındaki {@code pins} bölümünde varsa o kullanılır;
 * yoksa aracın ilk görülen tanımı güvenilir kabul edilir (trust on first use — bellek
 * içindedir, süreç yeniden başlarsa sıfırlanır; Faz 3'te PostgreSQL'e taşınacak).
 * <p>
 * Bir araç bir kez {@link PinStatus#CHANGED} durumuna geçtiğinde, tanımı eski haline
 * dönse bile süreç boyunca {@code CHANGED} kalır (sessizce geri dönüş saldırısına karşı).
 */
@Component
public class ToolPinRegistry {

    private static final Logger log = LoggerFactory.getLogger(ToolPinRegistry.class);

    private static final JsonMapper CANONICAL_JSON = JsonMapper.builder()
            .enable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY)
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
            .changeDefaultPropertyInclusion(incl -> incl
                    .withValueInclusion(JsonInclude.Include.NON_NULL)
                    .withContentInclusion(JsonInclude.Include.NON_NULL))
            .build();

    private final Map<String, PinState> states = new ConcurrentHashMap<>();

    @Autowired
    public ToolPinRegistry(PolicyEngine policyEngine) {
        this(policyEngine.pins());
    }

    public ToolPinRegistry(Map<String, String> staticPins) {
        Objects.requireNonNull(staticPins, "staticPins");
        staticPins.forEach((catalogName, expectedHash) ->
                states.put(catalogName, new PinState(expectedHash, false)));
    }

    /**
     * Upstream'den gelen orijinal (yeniden adlandırılmamış) araç tanımını beklenen parmak
     * iziyle karşılaştırır.
     */
    public PinStatus check(String catalogName, McpSchema.Tool tool) {
        Objects.requireNonNull(catalogName, "catalogName");
        Objects.requireNonNull(tool, "tool");

        String actual = fingerprint(tool);
        PinStatus[] status = new PinStatus[1];
        String[] expected = new String[1];

        states.compute(catalogName, (name, current) -> {
            if (current == null) {
                status[0] = PinStatus.TRUSTED;
                return new PinState(actual, false);
            }
            expected[0] = current.expectedHash();
            if (current.changed()) {
                status[0] = PinStatus.CHANGED;
                return current;
            }
            if (current.expectedHash().equals(actual)) {
                status[0] = PinStatus.MATCH;
                return current;
            }
            status[0] = PinStatus.CHANGED;
            return new PinState(current.expectedHash(), true);
        });

        if (status[0] == PinStatus.CHANGED) {
            log.error("Araç şeması değişti (schema pin uyuşmazlığı): upstream={} tool={} beklenen={} yeni={}",
                    upstreamOf(catalogName), catalogName, expected[0], actual);
        }
        return status[0];
    }

    /**
     * Orijinal araç tanımının kanonik JSON SHA-256 parmak izini (küçük harf hex) hesaplar.
     * {@code meta} ve {@code icons} alanları parmak izine dahil edilmez.
     */
    public static String fingerprint(McpSchema.Tool tool) {
        Objects.requireNonNull(tool, "tool");
        byte[] canonical = CANONICAL_JSON.writeValueAsBytes(PinnedTool.from(tool));
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(canonical);
            return HexFormat.of().formatHex(digest);
        }
        catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algoritması bulunamadı", e);
        }
    }

    private static String upstreamOf(String catalogName) {
        int dot = catalogName.indexOf(UpstreamToolCatalog.SEPARATOR);
        return dot > 0 ? catalogName.substring(0, dot) : catalogName;
    }

    /** Pin doğrulama sonucu. */
    public enum PinStatus {
        /** İlk kez görüldü ve güvenilir olarak kaydedildi (TOFU). */
        TRUSTED,
        /** Beklenen parmak iziyle eşleşti. */
        MATCH,
        /** Beklenen parmak izinden farklı (veya daha önce değişmiş). */
        CHANGED
    }

    private record PinState(String expectedHash, boolean changed) {
    }

    /** Parmak izine dahil edilen alanlar ({@code meta} ve {@code icons} hariç). */
    private record PinnedTool(
            String name,
            String title,
            String description,
            Object inputSchema,
            Object outputSchema,
            McpSchema.ToolAnnotations annotations) {

        static PinnedTool from(McpSchema.Tool tool) {
            return new PinnedTool(
                    tool.name(),
                    tool.title(),
                    tool.description(),
                    tool.inputSchema(),
                    tool.outputSchema(),
                    tool.annotations());
        }
    }
}
