package com.misfinanzas.expensetracker.config;

import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.security.AppUserDetailsService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.server.CookieSameSiteSupplier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.security.core.session.SessionRegistryImpl;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.rememberme.JdbcTokenRepositoryImpl;
import org.springframework.security.web.authentication.rememberme.PersistentTokenBasedRememberMeServices;
import org.springframework.security.web.authentication.rememberme.PersistentTokenRepository;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy;
import org.springframework.security.web.session.HttpSessionEventPublisher;

import javax.sql.DataSource;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;

/**
 * Authentication for everything except the public demo. Two chains share
 * {@link #common}: the production chain (form login by email, CSRF tokens,
 * DB-backed remember-me, session registry) and, for now, a permissive demo
 * chain that keeps the demo profile working until its auto-login arrives.
 *
 * <p>CSRF uses Spring Security's default session-backed token (rendered by
 * Thymeleaf's {@code th:action}); there is no origin check any more.
 */
@Configuration
@EnableWebSecurity
public class SecurityConfig {

    static final String REMEMBER_ME_COOKIE = "remember-me";
    static final Duration REMEMBER_ME_VALIDITY = Duration.ofDays(30);

    private static final String[] PUBLIC_PATHS = {
            "/login", "/error", "/locale/**", "/css/**", "/js/**", "/icons/**", "/manifest.webmanifest",
            "/actuator/health", "/actuator/health/**"
    };

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public UserDetailsService userDetailsService(UserRepository users) {
        return new AppUserDetailsService(users);
    }

    @Bean
    public SessionRegistry sessionRegistry() {
        return new SessionRegistryImpl();
    }

    /** Lets the registry see sessions end (logout, timeout) so it does not leak. */
    @Bean
    public HttpSessionEventPublisher httpSessionEventPublisher() {
        return new HttpSessionEventPublisher();
    }

    /** The session cookie's SameSite comes from server.servlet.session.cookie; this covers remember-me. */
    @Bean
    public CookieSameSiteSupplier rememberMeCookieSameSite() {
        return CookieSameSiteSupplier.ofLax().whenHasName(REMEMBER_ME_COOKIE);
    }

    @Bean
    @Profile("!demo")
    public PersistentTokenRepository persistentTokenRepository(DataSource dataSource) {
        JdbcTokenRepositoryImpl repository = new JdbcTokenRepositoryImpl();
        repository.setDataSource(dataSource);
        return repository; // the persistent_logins table is created by Flyway (V4)
    }

    /** The signing key is random per boot: persistent tokens do not depend on it, so remember-me survives a redeploy. */
    private static String randomKey() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    @Bean
    @Profile("!demo")
    public PersistentTokenBasedRememberMeServices rememberMeServices(
            UserDetailsService userDetailsService, PersistentTokenRepository tokens,
            @Value("${server.servlet.session.cookie.secure:true}") boolean secureCookies) {
        PersistentTokenBasedRememberMeServices services =
                new PersistentTokenBasedRememberMeServices(randomKey(), userDetailsService, tokens);
        services.setCookieName(REMEMBER_ME_COOKIE);
        services.setTokenValiditySeconds((int) REMEMBER_ME_VALIDITY.toSeconds());
        services.setUseSecureCookie(secureCookies);
        return services;
    }

    @Bean
    @Profile("!demo")
    public SecurityFilterChain appFilterChain(HttpSecurity http, PersistentTokenBasedRememberMeServices rememberMe,
                                              SessionRegistry sessionRegistry) throws Exception {
        common(http);
        http.authorizeHttpRequests(requests -> requests
                        .requestMatchers(PUBLIC_PATHS).permitAll()
                        .anyRequest().authenticated())
                .formLogin(form -> form
                        .loginPage("/login")
                        .usernameParameter("email")
                        .defaultSuccessUrl("/dashboard")
                        .failureUrl("/login?error"))
                .logout(logout -> logout.logoutUrl("/logout").logoutSuccessUrl("/login?logout"))
                .rememberMe(remember -> remember.rememberMeServices(rememberMe).key(rememberMe.getKey()))
                .sessionManagement(sessions -> sessions
                        .sessionFixation(fixation -> fixation.changeSessionId())
                        .sessionConcurrency(concurrency -> concurrency
                                .maximumSessions(-1)
                                .sessionRegistry(sessionRegistry)));
        return http.build();
    }

    /**
     * Interim demo chain: no login, every request allowed, CSRF still enforced.
     * Replaced by the demo auto-login of the next slice.
     */
    @Bean
    @Profile("demo")
    public SecurityFilterChain demoFilterChain(HttpSecurity http) throws Exception {
        common(http);
        http.authorizeHttpRequests(requests -> requests.anyRequest().permitAll());
        return http.build();
    }

    private static void common(HttpSecurity http) throws Exception {
        http.headers(headers -> headers
                .frameOptions(frames -> frames.deny())
                .referrerPolicy(referrer -> referrer.policy(ReferrerPolicy.SAME_ORIGIN))
                .contentSecurityPolicy(csp -> csp.policyDirectives("default-src 'self'")));
    }
}
