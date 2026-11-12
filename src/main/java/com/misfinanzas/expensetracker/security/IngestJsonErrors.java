package com.misfinanzas.expensetracker.security;

import com.fasterxml.jackson.core.io.JsonStringEncoder;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.AuthenticationException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * The error body of the ingest endpoint, {@code {"error":"<code>","message":"<text>"}} (spec R18). Both values are
 * JSON-escaped, because the resolver passes exception messages through; nothing from the request is put in them.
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
        response.getWriter().write("{\"error\":\"" + quote(code) + "\",\"message\":\"" + quote(message) + "\"}");
    }

    /** JSON string escaping (quote, backslash, control characters); some messages come from exceptions. */
    private static String quote(String text) {
        return new String(JsonStringEncoder.getInstance().quoteAsString(text));
    }

    /** The entry point of the ingest chain: a request nobody authenticated is a 401, never a redirect to /login. */
    public static void unauthorized(HttpServletRequest request, HttpServletResponse response,
                                    AuthenticationException exception) throws IOException {
        unauthorized(response);
    }

    public static void unauthorized(HttpServletResponse response) throws IOException {
        response.setHeader("WWW-Authenticate", "Bearer");
        write(response, HttpServletResponse.SC_UNAUTHORIZED, UNAUTHORIZED, "Missing or invalid token");
    }
}
