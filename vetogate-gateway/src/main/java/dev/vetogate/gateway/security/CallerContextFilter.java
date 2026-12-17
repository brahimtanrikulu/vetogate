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
 * Doğrulanmış JWT'den {@link CallerContext} üretir ve isteğe ekler (ADR-003).
 * <p>
 * Güvenlik zincirinde yetkilendirmeden sonra çalışır. Oturum kimliği sırasıyla
 * JWT claim'inden, {@code X-Gateway-Session} başlığından alınır ya da yeni üretilir;
 * kullanılan değer yanıtta aynı başlıkla döner.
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
            // Güvenlik zinciri bunu engellemeliydi; yine de kimliksiz istek geçmez.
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
                    "Geçersiz oturum kimliği: 8-64 karakter, harf, rakam, '.', '_' ya da '-'");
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
