package com.misfinanzas.expensetracker.web;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * Keeps the tone in a {@code tone} cookie (passive / normal / angry, one
 * year, SameSite=Lax). Not HttpOnly-sensitive: it holds no secret. Used
 * by {@link UserTonePreferenceResolver} when there is no app account and in
 * the public demo, where all visitors share one account.
 */
@Component
public class CookieTonePreferenceResolver implements TonePreferenceResolver {

    static final String COOKIE_NAME = "tone";
    static final Duration MAX_AGE = Duration.ofDays(365);

    @Override
    public Tone resolve(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies != null) {
            for (Cookie cookie : cookies) {
                if (COOKIE_NAME.equals(cookie.getName())) {
                    return Tone.fromValue(cookie.getValue());
                }
            }
        }
        return Tone.NORMAL;
    }

    @Override
    public void store(HttpServletRequest request, HttpServletResponse response, Tone tone) {
        ResponseCookie cookie = ResponseCookie.from(COOKIE_NAME, tone.key())
                .path("/")
                .maxAge(MAX_AGE)
                .sameSite("Lax")
                .secure(request.isSecure())
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
    }
}
