package com.misfinanzas.expensetracker.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.AuthenticationException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * The error body of the ingest endpoint, {@code {"error":"<code>","message":"<text>"}} (spec R18). Codes and
 * messages are fixed ASCII text, so nothing needs escaping and nothing from the request can end up in the body.
 */
public final class IngestJsonErrors {

    public static final String UNAUTHORIZED = "unauthorized";
    public static final String RATE_LIMITED = "rate_limited";
    public static final String PAYLOAD_TOO_LARGE = "payload_too_large";
    public static final String INTERNAL_ERROR = "internal_error";

    private IngestJsonErrors() {
    }

    public static void write(HttpServletResponse response, int status, String code, String message)
            throws IOException {
        response.setStatus(status);
        response.setContentType("application/json");
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write("{\"error\":\"" + code + "\",\"message\":\"" + message + "\"}");
    }

    /** The entry point of the ingest chain: a request nobody authenticated is a 401, never a redirect to /login. */
    public static void unauthorized(HttpServletRequest request, HttpServletResponse response,
                                    AuthenticationException exception) throws IOException {
        unauthorized(response);
    }

    static void unauthorized(HttpServletResponse response) throws IOException {
        response.setHeader("WWW-Authenticate", "Bearer");
        write(response, HttpServletResponse.SC_UNAUTHORIZED, UNAUTHORIZED, "Missing or invalid token");
    }
}
