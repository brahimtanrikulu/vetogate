package dev.vetogate.gateway.security;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

import dev.vetogate.gateway.tenancy.TenancyProperties;
import dev.vetogate.gateway.web.CorrelationIdFilter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Builds a {@link CallerContext} from the verified JWT and attaches it to the request (ADR-003).
 * <p>
 * Runs after authorization in the security filter chain. When multi-tenant mode is enabled,
 * validates the configured tenant claim against known tenants and rejects missing or unknown
 * tenants with HTTP 403 ({@code application/problem+json}). The session ID is taken from the JWT
 * claim, the {@code X-Gateway-Session} header, or generated fresh; the effective value is echoed
 * back in the response header.
 */
public class CallerContextFilter extends OncePerRequestFilter {

    public static final String SESSION_HEADER = "X-Gateway-Session";

    private static final String TENANT_FORBIDDEN_DETAIL = "Tenant is missing or unknown";

    private static final Pattern SESSION_FORMAT = Pattern.compile("[A-Za-z0-9._-]{8,64}");

    private static final Logger log = LoggerFactory.getLogger(CallerContextFilter.class);

    private final AgentIdentityProperties.Claims claims;

    private final TenancyProperties tenancyProperties;

    private final JsonMapper jsonMapper;

    public CallerContextFilter(AgentIdentityProperties properties) {
        this(properties, TenancyProperties.disabled(), JsonMapper.builder().build());
    }

    public CallerContextFilter(
            AgentIdentityProperties properties,
            TenancyProperties tenancyProperties,
            JsonMapper jsonMapper) {
        this.claims = Objects.requireNonNull(properties, "properties").claims();
        this.tenancyProperties = Objects.requireNonNull(tenancyProperties, "tenancyProperties");
        this.jsonMapper = Objects.requireNonNull(jsonMapper, "jsonMapper");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (!(authentication instanceof JwtAuthenticationToken token)) {
            // The security chain should have blocked this; reject unauthenticated requests defensively.
            response.sendError(HttpServletResponse.SC_UNAUTHORIZED);
            return;
        }
        Jwt jwt = token.getToken();

        String tenantId = null;
        if (tenancyProperties.enabled()) {
            Object rawClaim = jwt.getClaim(tenancyProperties.claim());
            String candidate = rawClaim instanceof String value ? value.trim() : null;
            if (candidate == null || candidate.isEmpty() || !tenancyProperties.isKnownTenant(candidate)) {
                log.info("Rejected request with missing or unknown tenant: path={} claim={} subject={}",
                        request.getRequestURI(), tenancyProperties.claim(), jwt.getSubject());
                writeTenantForbidden(response);
                return;
            }
            tenantId = candidate;
        }

        String sessionId = jwt.getClaimAsString(claims.session());
        if (sessionId == null) {
            sessionId = request.getHeader(SESSION_HEADER);
        }
        if (sessionId == null) {
            sessionId = UUID.randomUUID().toString();
        }
        else if (!SESSION_FORMAT.matcher(sessionId).matches()) {
            response.sendError(HttpServletResponse.SC_BAD_REQUEST,
                    "Invalid session ID: must be 8-64 characters of letters, digits, '.', '_', or '-'");
            return;
        }

        CallerContext caller = new CallerContext(
                jwt.getClaimAsString(claims.agent()),
                jwt.getClaimAsString(claims.onBehalfOf()),
                sessionId,
                (String) request.getAttribute(CorrelationIdFilter.ATTRIBUTE),
                tenantId);

        request.setAttribute(CallerContext.KEY, caller);
        response.setHeader(SESSION_HEADER, sessionId);
        MDC.put("agent_id", caller.agentId());
        MDC.put("session_id", caller.sessionId());
        if (tenantId != null) {
            MDC.put("tenant_id", tenantId);
        }
        try {
            chain.doFilter(request, response);
        }
        finally {
            MDC.remove("agent_id");
            MDC.remove("session_id");
            MDC.remove("tenant_id");
        }
    }

    private void writeTenantForbidden(HttpServletResponse response) throws IOException {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, TENANT_FORBIDDEN_DETAIL);
        problem.setTitle("Forbidden");
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        jsonMapper.writeValue(response.getOutputStream(), problem);
    }
}
