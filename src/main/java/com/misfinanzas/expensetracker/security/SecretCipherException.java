package com.misfinanzas.expensetracker.security;

/**
 * A stored secret could not be decrypted (wrong master key, wrong owner or
 * provider, tampering, unknown format). The message never carries key
 * material, and the cause is dropped on purpose.
 */
public class SecretCipherException extends RuntimeException {

    public SecretCipherException(String message) {
        super(message);
    }
}
