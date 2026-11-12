package com.misfinanzas.expensetracker.security;

import jakarta.servlet.http.HttpServletRequest;

/** Which requests belong to the ingest endpoint: {@code /api/ingest} and everything under it. */
public final class IngestPaths {

    public static final String BASE = "/api/ingest";

    private IngestPaths() {
    }

    /** True for {@code /api/ingest} and {@code /api/ingest/**}, after the context path; case-sensitive. */
    public static boolean isIngest(HttpServletRequest request) {
        String uri = request.getRequestURI();
        String path = uri.substring(Math.min(request.getContextPath().length(), uri.length()));
        return path.equals(BASE) || path.startsWith(BASE + "/");
    }
}
