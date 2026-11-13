package com.misfinanzas.expensetracker.security;

import com.misfinanzas.expensetracker.service.IngestIdentity;
import com.misfinanzas.expensetracker.service.IngestTokenService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Authenticates {@code /api/ingest/**} by the {@code Authorization: Bearer <token>} header, and only by it (spec
 * R6, R11, R17-R19). Every way to fail is the same 401, and a failure is counted against the client address (20 in
 * 15 minutes, then 429). An address over that budget is still served when it presents a valid token, because
 * mobile carriers share one address between many people (CGNAT) and other people's failures must not lock a
 * legitimate user out; its invalid attempts get 429 and are not recorded, so the block does not extend itself. The
 * database read this leaves open to a guessing client is accepted: nginx {@code limit_req} caps the request rate
 * per address in front of the application. A valid token never adds to the counter. An authenticated token is
 * limited to 60 requests an hour, and is stamped as used only once it passes that limit. The body is
 * capped at 16 KiB.
 *
 * <p>The token and the header are never logged. Anything unexpected is a JSON 500, never an HTML error page.
 */
public final class IngestBearerAuthenticationFilter extends OncePerRequestFilter {

    static final long MAX_BODY_BYTES = 16 * 1024;

    private static final Logger log = LoggerFactory.getLogger(IngestBearerAuthenticationFilter.class);

    /** A token is 43 base64url characters; anything else (or longer) is refused before it is hashed. */
    private static final Pattern BEARER = Pattern.compile("Bearer ([A-Za-z0-9_-]{43})");

    private final IngestTokenService tokens;
    private final IngestThrottle throttle;

    public IngestBearerAuthenticationFilter(IngestTokenService tokens, IngestThrottle throttle) {
        this.tokens = tokens;
        this.throttle = throttle;
    }

    /** Anything outside {@code /api/ingest} is not this filter's business, whatever it carries. */
    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !IngestPaths.isIngest(request);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        try {
            String address = ClientAddress.of(request.getRemoteAddr());
            boolean blocked = throttle.isFailureBlocked(address);
            Optional<IngestIdentity> identity = authenticate(request);
            if (identity.isEmpty()) {
                if (blocked) { // refused without recording, so the block does not extend itself
                    tooManyFailures(response);
                } else {
                    refuseFailure(response, address);
                }
                return;
            }
            if (!throttle.allowToken(identity.get().tokenId())) {
                response.setHeader("Retry-After", String.valueOf(IngestThrottle.TOKEN_WINDOW.toSeconds()));
                IngestJsonErrors.write(response, 429, IngestJsonErrors.RATE_LIMITED, "Too many requests for this token");
                return;
            }
            tokens.markUsed(identity.get()); // only a request within its limit writes
            if (request.getContentLengthLong() > MAX_BODY_BYTES) {
                IngestJsonErrors.write(response, 413, IngestJsonErrors.PAYLOAD_TOO_LARGE, "Request body is too large");
                return;
            }
            SecurityContext context = SecurityContextHolder.createEmptyContext();
            context.setAuthentication(new IngestAuthentication(identity.get())); // never saved: one request only
            SecurityContextHolder.setContext(context);
            try {
                chain.doFilter(new IngestBodyLimitRequest(request, MAX_BODY_BYTES), response);
            } finally {
                SecurityContextHolder.clearContext(); // the thread goes back to the pool without an identity
            }
        } catch (Exception e) {
            if (IngestPayloadTooLargeException.isIn(e)) { // the body outgrew the cap while it was being read
                if (!response.isCommitted()) {
                    response.resetBuffer();
                    IngestJsonErrors.write(response, 413, IngestJsonErrors.PAYLOAD_TOO_LARGE, "Request body is too large");
                }
                return;
            }
            // The exception is logged, the request is not: neither the header nor the body can leak.
            log.error("Ingest request failed", e);
            if (!response.isCommitted()) {
                response.resetBuffer();
                IngestJsonErrors.write(response, 500, IngestJsonErrors.INTERNAL_ERROR, "Unexpected error");
            }
        }
    }

    private Optional<IngestIdentity> authenticate(HttpServletRequest request) {
        String header = request.getHeader("Authorization");
        if (header == null) {
            return Optional.empty();
        }
        Matcher matcher = BEARER.matcher(header);
        return matcher.matches() ? tokens.identify(matcher.group(1)) : Optional.empty();
    }

    private void refuseFailure(HttpServletResponse response, String address) throws IOException {
        if (!throttle.allowFailure(address)) {
            tooManyFailures(response);
            return;
        }
        IngestJsonErrors.unauthorized(response);
    }

    private static void tooManyFailures(HttpServletResponse response) throws IOException {
        response.setHeader("Retry-After", String.valueOf(IngestThrottle.FAILURE_WINDOW.toSeconds()));
        IngestJsonErrors.write(response, 429, IngestJsonErrors.RATE_LIMITED, "Too many failed attempts");
    }
}
