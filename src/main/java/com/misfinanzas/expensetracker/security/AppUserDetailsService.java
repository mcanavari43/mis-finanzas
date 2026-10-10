package com.misfinanzas.expensetracker.security;

import com.misfinanzas.expensetracker.repository.UserRepository;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;

import java.util.Locale;

/**
 * Loads an account by email (trimmed, lower-cased). A disabled account is
 * returned with {@code isEnabled() == false}, so the standard status check
 * rejects it for both form login and remember-me.
 */
public class AppUserDetailsService implements UserDetailsService {

    private final UserRepository users;

    public AppUserDetailsService(UserRepository users) {
        this.users = users;
    }

    @Override
    public UserDetails loadUserByUsername(String username) throws UsernameNotFoundException {
        if (username == null) {
            throw new UsernameNotFoundException("No credentials");
        }
        String email = username.strip().toLowerCase(Locale.ROOT);
        return users.findByEmail(email)
                .map(AppUserPrincipal::from)
                .orElseThrow(() -> new UsernameNotFoundException("Unknown account"));
    }
}
