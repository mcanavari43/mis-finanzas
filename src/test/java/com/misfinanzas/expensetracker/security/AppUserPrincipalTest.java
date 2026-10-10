package com.misfinanzas.expensetracker.security;

import com.misfinanzas.expensetracker.domain.UserRole;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.GrantedAuthority;

import static org.assertj.core.api.Assertions.assertThat;

class AppUserPrincipalTest {

    private AppUserPrincipal principal(long id, UserRole role) {
        return new AppUserPrincipal(id, "ana@example.com", "$2a$secret-hash", role, true);
    }

    @Test
    void exposesTheEmailAsUsernameAndTheRoleAsAuthority() {
        AppUserPrincipal admin = principal(7, UserRole.ADMIN);
        AppUserPrincipal user = principal(8, UserRole.USER);

        assertThat(admin.getUsername()).isEqualTo("ana@example.com");
        assertThat(admin.getUserId()).isEqualTo(7);
        assertThat(admin.getAuthorities()).extracting(GrantedAuthority::getAuthority).containsExactly("ROLE_ADMIN");
        assertThat(user.getAuthorities()).extracting(GrantedAuthority::getAuthority).containsExactly("ROLE_USER");
    }

    @Test
    void reflectsTheEnabledFlag() {
        AppUserPrincipal disabled = new AppUserPrincipal(1, "ana@example.com", "h", UserRole.USER, false);

        assertThat(disabled.isEnabled()).isFalse();
        assertThat(principal(1, UserRole.USER).isEnabled()).isTrue();
    }

    @Test
    void toStringNeverShowsThePasswordHash() {
        assertThat(principal(7, UserRole.USER).toString()).doesNotContain("secret-hash").doesNotContain("$2a$");
    }

    @Test
    void eraseCredentialsClearsThePasswordHash() {
        AppUserPrincipal principal = principal(7, UserRole.USER);

        principal.eraseCredentials();

        assertThat(principal.getPassword()).isNull();
    }

    @Test
    void equalityIsByUserIdSoSessionsOfTheSameAccountMatch() {
        assertThat(principal(7, UserRole.USER)).isEqualTo(principal(7, UserRole.ADMIN)).hasSameHashCodeAs(principal(7, UserRole.USER));
        assertThat(principal(7, UserRole.USER)).isNotEqualTo(principal(8, UserRole.USER));
    }
}
