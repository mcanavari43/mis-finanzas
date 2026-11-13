package com.misfinanzas.expensetracker.security;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class AdminOnlyAccessTest {

    private final AdminOnlyAccess access = new AdminOnlyAccess(
            List.of("/admin/**", "/settings", "/settings/password", "/login", "/locale/**"));

    @ParameterizedTest
    @ValueSource(strings = {"/admin", "/admin/users", "/settings", "/settings/password", "/login", "/locale/es"})
    void allowsWhatIsOnTheList(String path) {
        assertThat(access.allows(path)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/", "/dashboard", "/transactions/5/edit", "/settings/ai", "/settings/currency",
            "/settings/", "/ADMIN", "/administrator", "/anything-new"})
    void everythingElseIsRefused(String path) {
        assertThat(access.allows(path)).isFalse();
    }

    @Test
    void judgesSavedRequestUrlsByTheirPathAlone() {
        assertThat(access.allowsUrl("http://localhost/admin/users?x=1")).isTrue();
        assertThat(access.allowsUrl("http://localhost/transactions?from=2026-01-01")).isFalse();
        assertThat(access.allowsUrl("not a url")).isFalse();
    }
}
