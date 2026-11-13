package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.domain.User;

import java.util.Locale;

/**
 * Starts email verification for an account created by public (invitation-less) sign-up. It runs inside the sign-up
 * transaction, so a rolled-back sign-up starts nothing. In the application it is
 * {@code EmailVerificationService.startVerification(User, Locale)} (#183); {@link #none()} does nothing.
 */
@FunctionalInterface
public interface SignUpVerification {

    /** Called once per account created without an invitation, inside its transaction, after the insert. */
    void startVerification(User user, Locale locale);

    static SignUpVerification none() {
        return (user, locale) -> { };
    }
}
