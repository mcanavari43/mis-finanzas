package com.misfinanzas.expensetracker.service;

/**
 * Whether anyone may create an account without an invitation ({@code app.registration.*}), and the caps that
 * bound abuse while it is on: accounts per client address per day, and accounts in total per day. Off by default;
 * invitations keep working either way.
 *
 * @param open           true to accept sign-ups without an invitation
 * @param maxPerIpPerDay accounts one client address may create in any 24 hours
 * @param maxPerDay      new USER accounts in any 24 hours past which sign-ups without an invitation are refused
 *                       (invited accounts count toward it but are never refused by it)
 */
public record OpenRegistrationPolicy(boolean open, int maxPerIpPerDay, int maxPerDay) {

    public OpenRegistrationPolicy {
        if (maxPerIpPerDay < 1) {
            throw new IllegalStateException("app.registration.max-per-ip-per-day must be at least 1");
        }
        if (maxPerDay < 1) {
            throw new IllegalStateException("app.registration.max-per-day must be at least 1");
        }
    }

    /** Invitation-only, with the default caps. */
    public static OpenRegistrationPolicy closed() {
        return new OpenRegistrationPolicy(false, 3, 50);
    }
}
