package com.misfinanzas.expensetracker.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Where the user's insights tone is remembered. Today a cookie
 * ({@link CookieTonePreferenceResolver}); the upcoming multi-user change can
 * swap in per-user storage behind this interface without touching the
 * controllers or templates.
 */
public interface TonePreferenceResolver {

    /** The current tone; {@link Tone#NORMAL} when none (or an invalid one) is stored. */
    Tone resolve(HttpServletRequest request);

    void store(HttpServletRequest request, HttpServletResponse response, Tone tone);
}
