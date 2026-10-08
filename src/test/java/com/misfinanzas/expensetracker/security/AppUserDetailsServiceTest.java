package com.misfinanzas.expensetracker.security;

import com.misfinanzas.expensetracker.domain.User;
import com.misfinanzas.expensetracker.domain.UserRole;
import com.misfinanzas.expensetracker.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.authentication.AccountStatusUserDetailsChecker;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AppUserDetailsServiceTest {

    private final UserRepository users = mock(UserRepository.class);
    private final AppUserDetailsService service = new AppUserDetailsService(users);

    private User user(long id, boolean enabled) {
        User user = new User("ana@example.com", "$2a$hash", UserRole.USER, Instant.parse("2026-10-08T10:00:00Z"));
        ReflectionTestUtils.setField(user, "id", id);
        ReflectionTestUtils.setField(user, "enabled", enabled);
        return user;
    }

    @Test
    void loadsTheAccountByNormalizedEmail() {
        when(users.findByEmail("ana@example.com")).thenReturn(Optional.of(user(42, true)));

        UserDetails details = service.loadUserByUsername("  Ana@Example.COM ");

        assertThat(details).isInstanceOfSatisfying(AppUserPrincipal.class, principal -> {
            assertThat(principal.getUserId()).isEqualTo(42);
            assertThat(principal.getPassword()).isEqualTo("$2a$hash");
            assertThat(principal.isEnabled()).isTrue();
        });
    }

    @Test
    void unknownEmailIsNotFound() {
        when(users.findByEmail("nobody@example.com")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.loadUserByUsername("nobody@example.com"))
                .isInstanceOf(UsernameNotFoundException.class);
    }

    @Test
    void aDisabledAccountIsRejectedByTheStandardStatusCheck() {
        when(users.findByEmail("ana@example.com")).thenReturn(Optional.of(user(42, false)));

        UserDetails details = service.loadUserByUsername("ana@example.com");

        assertThat(details.isEnabled()).isFalse();
        assertThatThrownBy(() -> new AccountStatusUserDetailsChecker().check(details))
                .isInstanceOf(DisabledException.class);
    }

    @Test
    void aNullUsernameIsNotFound() {
        assertThatThrownBy(() -> service.loadUserByUsername(null)).isInstanceOf(UsernameNotFoundException.class);
    }
}
