package dev.vetogate.gateway.security;

import java.io.IOException;
import java.util.UUID;
import java.util.regex.Pattern;

import dev.vetogate.gateway.web.CorrelationIdFilter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Builds a {@link CallerContext} from the verified JWT and attaches it to the request (ADR-003).
 * <p>
 * Runs after authorization in the security filter chain. The session ID is taken from the JWT
 * claim, the {@code X-Gateway-Session} header, or generated fresh; the effective value is echoed
 * back in the response header.
 */
public class CallerContextFilter extends OncePerRequestFilter {

    public static final String SESSION_HEADER = "X-Gateway-Session";

    private static final Pattern SESSION_FORMAT = Pattern.compile("[A-Za-z0-9._-]{8,64}");

    private final AgentIdentityProperties.Claims claims;

    public CallerContextFilter(AgentIdentityProperties properties) {
        this.claims = properties.claims();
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
                (String) request.getAttribute(CorrelationIdFilter.ATTRIBUTE));

        request.setAttribute(CallerContext.KEY, caller);
        response.setHeader(SESSION_HEADER, sessionId);
        MDC.put("agent_id", caller.agentId());
        MDC.put("session_id", caller.sessionId());
        try {
            chain.doFilter(request, response);
        }
        finally {
            MDC.remove("agent_id");
            MDC.remove("session_id");
        }
    }
}
