package com.misfinanzas.expensetracker.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Objects;

/**
 * Creates and fingerprints single-use account tokens (invitations, password
 * resets). A token is 32 bytes from {@link SecureRandom}, base64url without
 * padding (43 characters). Only {@link #hash(String)} of it is ever stored, so
 * a database leak does not yield usable links.
 */
public final class TokenCodec {

    private static final int TOKEN_BYTES = 32;

    private final SecureRandom random = new SecureRandom();

    /** A fresh raw token; show it once and never store or log it. */
    public String newToken() {
        byte[] bytes = new byte[TOKEN_BYTES];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /** Lowercase hex SHA-256 of the raw token: what the database keeps. */
    public static String hash(String rawToken) {
        Objects.requireNonNull(rawToken, "rawToken");
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(rawToken.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e); // SHA-256 is mandatory in every JRE
        }
    }
}
