package com.misfinanzas.expensetracker.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;

/**
 * Remembers the email typed in a failed sign-in so the login page can prefill it. It lives in
 * the visitor's own session (never in the URL, so it stays out of logs, history and Referer)
 * and is one-shot: {@link #recall} removes it. It is only the text the visitor typed, so it
 * says nothing about whether an account exists.
 */
public final class LoginEmailMemory {

    /** Same cap as the email column and the other email inputs. */
    public static final int MAX_LENGTH = 254;

    private static final String ATTRIBUTE = LoginEmailMemory.class.getName() + ".EMAIL";

    private LoginEmailMemory() {
    }

    /** Stores the typed email (trimmed, capped); a blank one is ignored and creates no session. */
    public static void remember(HttpServletRequest request, String email) {
        if (email == null || email.isBlank()) {
            return;
        }
        String value = email.strip();
        if (value.length() > MAX_LENGTH) {
            value = value.substring(0, MAX_LENGTH);
        }
        request.getSession(true).setAttribute(ATTRIBUTE, value);
    }

    /** Returns the remembered email, or null, and forgets it. Never creates a session. */
    public static String recall(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session == null) {
            return null;
        }
        Object value = session.getAttribute(ATTRIBUTE);
        session.removeAttribute(ATTRIBUTE);
        return value instanceof String email ? email : null;
    }
}
