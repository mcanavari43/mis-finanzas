package com.misfinanzas.expensetracker.support;

import com.misfinanzas.expensetracker.domain.UserRole;
import com.misfinanzas.expensetracker.security.AppUserPrincipal;

/** Authenticated principals for MockMvc tests: {@code .with(user(TestUsers.principal(1)))}. */
public final class TestUsers {

    private TestUsers() {
    }

    /** An enabled USER with the given id (email {@code user<id>@example.com}). */
    public static AppUserPrincipal principal(long userId) {
        return new AppUserPrincipal(userId, "user" + userId + "@example.com", "{noop}unused", UserRole.USER, true);
    }

    /** An enabled ADMIN with the given id. */
    public static AppUserPrincipal admin(long userId) {
        return new AppUserPrincipal(userId, "admin" + userId + "@example.com", "{noop}unused", UserRole.ADMIN, true);
    }
}
