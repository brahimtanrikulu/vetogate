package dev.vetogate.gateway.policy;

import java.net.URI;
import java.time.Duration;
import java.util.regex.Pattern;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Policy and schema pinning settings ({@code vetogate.policy}).
 *
 * @param location    Spring {@code Resource} location of the policy YAML file ({@code classpath:...} or {@code file:...});
 *                    required for {@link PolicyEngineType#YAML}, optional (pins only) for {@link PolicyEngineType#OPA}
 * @param onPinChange action to take when a tool schema changes ({@code block} or {@code high})
 * @param engine      policy decision backend ({@code yaml} or {@code opa})
 * @param opa         Open Policy Agent (OPA) REST Data API settings
 */
@ConfigurationProperties("vetogate.policy")
public record PolicyProperties(
        String location,
        @DefaultValue("block") PinChangeAction onPinChange,
        @DefaultValue("yaml") PolicyEngineType engine,
        @DefaultValue Opa opa) {

    @ConstructorBinding
    public PolicyProperties {
        onPinChange = onPinChange == null ? PinChangeAction.BLOCK : onPinChange;
        engine = engine == null ? PolicyEngineType.YAML : engine;
        opa = opa == null ? Opa.defaults() : opa;
        if (engine == PolicyEngineType.OPA && (opa.url() == null || opa.url().isBlank())) {
            throw new IllegalArgumentException(
                    "vetogate.policy.opa.url must be set to an absolute http or https URL when vetogate.policy.engine=opa");
        }
    }

    /** Convenience constructor for YAML-mode configuration without OPA settings. */
    public PolicyProperties(String location, PinChangeAction onPinChange) {
        this(location, onPinChange, PolicyEngineType.YAML, Opa.defaults());
    }

    /**
     * Open Policy Agent (OPA) REST Data API settings ({@code vetogate.policy.opa}).
     *
     * @param url          OPA base URL (absolute {@code http} or {@code https} URL; required when {@code engine=opa})
     * @param decisionPath OPA Data API path for tool call decisions (under {@code /v1/data/})
     * @param visiblePath  OPA Data API path for tool visibility checks (under {@code /v1/data/})
     * @param timeout      HTTP connect and request timeout for OPA calls
     * @param versionLabel fallback policy version label prefixed with {@code opa:} when OPA omits {@code policy_version}
     */
    public record Opa(
            String url,
            @DefaultValue(DEFAULT_DECISION_PATH) String decisionPath,
            @DefaultValue(DEFAULT_VISIBLE_PATH) String visiblePath,
            @DefaultValue("2s") Duration timeout,
            @DefaultValue(DEFAULT_VERSION_LABEL) String versionLabel) {

        /** Default OPA Data API document path for {@code evaluate} decisions. */
        public static final String DEFAULT_DECISION_PATH = "vetogate/decision";

        /** Default OPA Data API document path for {@code isVisible} checks. */
        public static final String DEFAULT_VISIBLE_PATH = "vetogate/visible";

        /** Default HTTP connect and request timeout for OPA queries. */
        public static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(2);

        /** Default policy version label used when OPA omits {@code policy_version}. */
        public static final String DEFAULT_VERSION_LABEL = "opa";

        private static final Pattern OPA_PATH = Pattern.compile("[A-Za-z0-9_]+(?:/[A-Za-z0-9_]+)*");

        public static Opa defaults() {
            return new Opa(null, DEFAULT_DECISION_PATH, DEFAULT_VISIBLE_PATH, DEFAULT_TIMEOUT, DEFAULT_VERSION_LABEL);
        }

        public Opa {
            if (url == null || url.isBlank()) {
                url = null;
            }
            else {
                url = url.trim();
                validateUrl(url);
            }
            decisionPath = decisionPath == null ? DEFAULT_DECISION_PATH : decisionPath;
            validatePath(decisionPath, "vetogate.policy.opa.decision-path");
            visiblePath = visiblePath == null ? DEFAULT_VISIBLE_PATH : visiblePath;
            validatePath(visiblePath, "vetogate.policy.opa.visible-path");
            timeout = timeout == null ? DEFAULT_TIMEOUT : timeout;
            if (timeout.isZero() || timeout.isNegative()) {
                throw new IllegalArgumentException("vetogate.policy.opa.timeout must be positive");
            }
            versionLabel = (versionLabel == null || versionLabel.isBlank())
                    ? DEFAULT_VERSION_LABEL
                    : versionLabel.trim();
        }

        /** Returns the configured OPA base URL without trailing slashes, or {@code null} when unset. */
        public String normalizedUrl() {
            if (url == null) {
                return null;
            }
            String value = url;
            while (value.endsWith("/")) {
                value = value.substring(0, value.length() - 1);
            }
            return value;
        }

        private static void validateUrl(String value) {
            URI uri;
            try {
                uri = URI.create(value);
            }
            catch (IllegalArgumentException e) {
                throw new IllegalArgumentException(
                        "vetogate.policy.opa.url must be a valid absolute http or https URL: " + value, e);
            }
            String scheme = uri.getScheme();
            if (!uri.isAbsolute()
                    || uri.isOpaque()
                    || scheme == null
                    || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))
                    || uri.getHost() == null
                    || uri.getHost().isBlank()) {
                throw new IllegalArgumentException(
                        "vetogate.policy.opa.url must be an absolute http or https URL with a host: " + value);
            }
            if (uri.getRawQuery() != null || uri.getRawFragment() != null) {
                throw new IllegalArgumentException(
                        "vetogate.policy.opa.url must not contain a query string or fragment: " + value);
            }
        }

        private static void validatePath(String value, String propertyName) {
            if (!OPA_PATH.matcher(value).matches()) {
                throw new IllegalArgumentException(propertyName
                        + " must match [A-Za-z0-9_/]+ without leading, trailing, or consecutive slashes: '"
                        + value + "'");
            }
        }
    }
}
