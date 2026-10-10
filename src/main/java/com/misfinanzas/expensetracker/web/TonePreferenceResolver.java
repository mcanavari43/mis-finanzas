package com.misfinanzas.expensetracker.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Where the user's insights tone is remembered: the signed-in account's
 * {@code users.tone} column ({@link UserTonePreferenceResolver}), or a cookie
 * ({@link CookieTonePreferenceResolver}) when no account applies.
 */
public interface TonePreferenceResolver {

    /** The current tone; {@link Tone#NORMAL} when none (or an invalid one) is stored. */
    Tone resolve(HttpServletRequest request);

    void store(HttpServletRequest request, HttpServletResponse response, Tone tone);
}
