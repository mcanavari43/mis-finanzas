package com.misfinanzas.expensetracker.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Set;

/**
 * Lightweight mitigation for cross-site forged writes. This app has no
 * authentication layer (private Tailscale-only network, accepted design
 * tradeoff) so Spring Security / CSRF tokens are deliberately out of scope,
 * but any device reachable on that network could still POST a forged
 * request to create/edit/delete a transaction from another origin. Rejects
 * state-changing requests (POST/PUT/DELETE) whose {@code Origin} header, if
 * present, does not match this server's own scheme/host/port.
 */
@Component
public class SameOriginWriteFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(SameOriginWriteFilter.class);
    private static final Set<String> UNSAFE_METHODS = Set.of("POST", "PUT", "DELETE");

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        if (UNSAFE_METHODS.contains(request.getMethod())) {
            String origin = request.getHeader("Origin");
            if (!OriginValidator.isSameOrigin(origin, request.getScheme(), request.getServerName(),
                    request.getServerPort())) {
                log.warn("Rejected cross-origin {} request to {} from Origin={}", request.getMethod(),
                        LogSanitizer.clean(request.getRequestURI()), LogSanitizer.clean(origin));
                response.sendError(HttpServletResponse.SC_FORBIDDEN, "Cross-origin request rejected");
                return;
            }
        }
        filterChain.doFilter(request, response);
    }
}
