package com.misfinanzas.expensetracker.security;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class LoginThrottleFilterTest {

    @Test
    void theEmailPartOfTheKeyIsNormalizedLikeTheLoginDoes() {
        assertThat(LoginThrottleFilter.emailKey("  Ana@Example.COM ", "10.0.0.1"))
                .isEqualTo(LoginThrottleFilter.emailKey("ana@example.com", "10.0.0.1"));
        assertThat(LoginThrottleFilter.emailKey("ana@example.com", "10.0.0.1"))
                .isNotEqualTo(LoginThrottleFilter.emailKey("ana@example.com", "10.0.0.2"))
                .isNotEqualTo(LoginThrottleFilter.emailKey("ben@example.com", "10.0.0.1"));
    }

    @Test
    void aHugeEmailCannotInflateTheKey() {
        String huge = "a".repeat(2_000_000) + "@example.com";
        String otherHuge = "b".repeat(2_000_000) + "@example.com";

        String key = LoginThrottleFilter.emailKey(huge, "10.0.0.1");

        assertThat(key.length()).isLessThan(200);
        assertThat(key).isNotEqualTo(LoginThrottleFilter.emailKey(otherHuge, "10.0.0.1"));
        assertThat(LoginThrottleFilter.emailKey(null, "10.0.0.1")).isEqualTo(LoginThrottleFilter.emailKey("", "10.0.0.1"));
    }
}
