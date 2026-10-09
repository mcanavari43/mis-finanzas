package com.misfinanzas.expensetracker.config;

import com.misfinanzas.expensetracker.security.SecretCipher;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

import java.util.Arrays;
import java.util.Base64;

/**
 * Builds the cipher that protects every user's AI key. Outside the demo
 * profile the application refuses to start without a valid
 * {@code APP_MASTER_KEY} (base64 of exactly 32 bytes): running without one
 * would mean storing keys unprotected or silently losing them. The demo has no
 * cipher at all because it never stores a key.
 *
 * <p>The failure message never echoes the configured value.
 */
@Configuration
@Profile("!demo")
public class CryptoConfig {

    static final String SETUP_HINT = "Generate one with `openssl rand -base64 32` and set it as APP_MASTER_KEY "
            + "(see deploy/README.md, section 13.10).";

    @Bean
    public SecretCipher secretCipher(@Value("${app.master-key:}") String configured) {
        String encoded = configured == null ? "" : configured.trim();
        if (encoded.isEmpty()) {
            throw new IllegalStateException("APP_MASTER_KEY is not set. It encrypts the users' AI keys and is "
                    + "required outside the demo profile. " + SETUP_HINT);
        }
        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(encoded);
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("APP_MASTER_KEY is not valid base64. " + SETUP_HINT);
        }
        try {
            if (decoded.length != 32) {
                throw new IllegalStateException("APP_MASTER_KEY must be the base64 of exactly 32 bytes (got "
                        + decoded.length + "). " + SETUP_HINT);
            }
            return new SecretCipher(decoded);
        } finally {
            Arrays.fill(decoded, (byte) 0);
        }
    }
}
