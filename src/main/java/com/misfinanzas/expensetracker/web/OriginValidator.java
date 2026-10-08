package com.misfinanzas.expensetracker.web;

import java.net.URI;

/**
 * Pure same-origin comparison used by {@link SameOriginWriteFilter} to
 * decide whether a state-changing request's {@code Origin} header matches
 * the server's own scheme/host/port.
 */
final class OriginValidator {

    private OriginValidator() {
    }

    /**
     * An absent {@code Origin} header is treated as same-origin: browsers
     * only send it for cross-origin/CORS-relevant requests, and non-browser
     * clients (curl, health checks) never send it at all — this app has no
     * auth layer to protect beyond forged cross-site writes, so a missing
     * header is not itself a signal of an attack.
     */
    static boolean isSameOrigin(String originHeader, String requestScheme, String requestHost, int requestPort) {
        if (originHeader == null) {
            return true;
        }
        URI origin;
        try {
            origin = URI.create(originHeader);
        } catch (IllegalArgumentException e) {
            return false;
        }
        int originPort = normalizePort(origin.getPort(), origin.getScheme());
        int normalizedRequestPort = normalizePort(requestPort, requestScheme);
        return requestScheme.equalsIgnoreCase(origin.getScheme())
                && requestHost.equalsIgnoreCase(origin.getHost())
                && normalizedRequestPort == originPort;
    }

    private static int normalizePort(int port, String scheme) {
        if (port != -1) {
            return port;
        }
        return "https".equalsIgnoreCase(scheme) ? 443 : 80;
    }
}
