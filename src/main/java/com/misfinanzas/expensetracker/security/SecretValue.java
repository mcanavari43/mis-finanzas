package com.misfinanzas.expensetracker.security;

import java.util.Objects;

/**
 * A decrypted secret held only for the duration of a call. {@link #toString()}
 * is masked so the value cannot reach a log line or a response by accident;
 * the one way to read it is the explicit {@link #reveal()}.
 */
public final class SecretValue {

    private final String value;

    public SecretValue(String value) {
        this.value = Objects.requireNonNull(value, "value");
    }

    public String reveal() {
        return value;
    }

    @Override
    public String toString() {
        return "****";
    }
}
