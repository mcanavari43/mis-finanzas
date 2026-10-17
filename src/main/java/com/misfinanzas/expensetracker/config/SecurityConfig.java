package com.misfinanzas.expensetracker.config;

import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.security.AppUserDetailsService;
import com.misfinanzas.expensetracker.security.AppUserPrincipal;
import com.misfinanzas.expensetracker.security.DefaultCategoriesOnLanguageSwitch;
import com.misfinanzas.expensetracker.security.DefaultCategoriesOnSignIn;
import com.misfinanzas.expensetracker.security.DemoAutoLoginFilter;
import com.misfinanzas.expensetracker.security.HiddenAdminHandlers;
import com.misfinanzas.expensetracker.security.LoginOutcomeHandlers;
import com.misfinanzas.expensetracker.security.LoginThrottleFilter;
import com.misfinanzas.expensetracker.security.RateLimiter;
import com.misfinanzas.expensetracker.security.SessionRevoker;
import com.misfinanzas.expensetracker.security.SignInAwareRememberMeServices;
import com.misfinanzas.expensetracker.service.CategoryService;
import com.misfinanzas.expensetracker.security.SlidingWindowRateLimiter;
import com.misfinanzas.expensetracker.web.ContactController;
import com.misfinanzas.expensetracker.web.PrivacyController;
import jakarta.servlet.DispatcherType;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.server.CookieSameSiteSupplier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.security.core.session.SessionRegistryImpl;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.access.AccessDeniedHandlerImpl;
import org.springframework.security.web.access.RequestMatcherDelegatingAccessDeniedHandler;
import org.springframework.security.web.authentication.DelegatingAuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.LoginUrlAuthenticationEntryPoint;
import org.springframework.security.web.authentication.rememberme.JdbcTokenRepositoryImpl;
import org.springframework.security.web.authentication.rememberme.PersistentTokenBasedRememberMeServices;
import org.springframework.security.web.authentication.rememberme.PersistentTokenRepository;
import org.springframework.web.servlet.LocaleResolver;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.session.HttpSessionEventPublisher;
import org.springframework.security.web.util.matcher.AndRequestMatcher;
import org.springframework.security.web.util.matcher.DispatcherTypeRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;

import javax.sql.DataSource;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * Authentication for everything except the public demo. Two chains share
 * {@link #common}: the production chain (form login by email, CSRF tokens,
 * DB-backed remember-me, session registry) and the demo chain, which signs
 * every visitor in as the demo user.
 *
 * <p>CSRF uses Spring Security's default session-backed token (rendered by
 * Thymeleaf's {@code th:action}); there is no origin check any more.
 */
@Configuration
@EnableWebSecurity
public class SecurityConfig {

    static final String REMEMBER_ME_COOKIE = "remember-me";
    static final Duration REMEMBER_ME_VALIDITY = Duration.ofDays(30);

    private static final String ADMIN_PATHS = "/admin/**";

    /** Exactly the bare domain: {@code /} with nothing after it. */
    private static final String LANDING_PATH = "/";

    private static final String[] PUBLIC_PATHS = {
            "/login", "/register", "/register/**", "/reset", "/reset/**", "/error", "/locale/**",
            "/actuator/health", "/actuator/health/**"
    };

    /**
     * Static files of the PWA shell: served by {@link #staticAssetsFilterChain} (and by the demo chain). That chain
     * is permitAll, so never map a controller under these prefixes.
     */
    private static final String[] STATIC_PATHS = {"/css/**", "/js/**", "/icons/**", "/landing/**", "/manifest.webmanifest"};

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

    /** Also present in the demo: the upload limit lives in a controller, whatever the profile. */
    @Bean
    public RateLimiter rateLimiter(Clock clock) {
        return new SlidingWindowRateLimiter(clock, SlidingWindowRateLimiter.DEFAULT_MAX_KEYS);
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
    public SessionRevoker sessionRevoker(SessionRegistry sessionRegistry, PersistentTokenRepository tokens) {
        return new SessionRevoker(sessionRegistry, tokens);
    }

    /**
     * Runs on form login and on remember-me sign-in: an account without categories gets the default ones.
     * Not in the demo, whose seeder brings the demo user's categories.
     */
    @Bean
    @Profile("!demo")
    public DefaultCategoriesOnSignIn defaultCategoriesOnSignIn(CategoryService categoryService,
                                                               LocaleResolver localeResolver) {
        return new DefaultCategoriesOnSignIn(categoryService, localeResolver);
    }

    /**
     * Runs when the ES/IT switch changes the language: the signed-in account's default categories follow it.
     * Not in the demo, whose one account is shared by every visitor.
     */
    @Bean
    @Profile("!demo")
    public DefaultCategoriesOnLanguageSwitch defaultCategoriesOnLanguageSwitch(CategoryService categoryService) {
        return new DefaultCategoriesOnLanguageSwitch(categoryService);
    }

    @Bean
    @Profile("!demo")
    public PersistentTokenBasedRememberMeServices rememberMeServices(
            UserDetailsService userDetailsService, PersistentTokenRepository tokens,
            DefaultCategoriesOnSignIn onSignIn, Clock clock,
            @Value("${server.servlet.session.cookie.secure:true}") boolean secureCookies) {
        PersistentTokenBasedRememberMeServices services =
                new SignInAwareRememberMeServices(randomKey(), userDetailsService, tokens, onSignIn, clock);
        services.setCookieName(REMEMBER_ME_COOKIE);
        services.setTokenValiditySeconds((int) REMEMBER_ME_VALIDITY.toSeconds());
        services.setUseSecureCookie(secureCookies);
        return services;
    }

    /**
     * The public static files get their own chain, without remember-me. On a cold start the installed PWA asks for
     * the page and its assets in parallel, all with the same remember-me cookie and no session. If every one of
     * those requests tried to redeem the cookie, the first would rotate the token and the rest would present the old
     * one: Spring Security reads that as cookie theft, answers 500 and deletes every token of the user. Only page
     * requests (the app chain) redeem it. Same security headers as the app chain. It creates no session by itself; only the 404
     * page of an unknown file may start one, because it renders the language forms with their CSRF token.
     */
    @Bean
    @Order(1)
    @Profile("!demo")
    public SecurityFilterChain staticAssetsFilterChain(HttpSecurity http) throws Exception {
        common(http);
        http.securityMatcher(staticPathMatchers())
                .authorizeHttpRequests(requests -> requests.anyRequest().permitAll())
                // CSRF stays on (the token is only loaded when used): the 404 page of an unknown /landing/... path
                // renders the language forms with their token, which the error dispatch takes from this chain.
                .sessionManagement(sessions -> sessions.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(cache -> cache.disable());
        return http.build();
    }

    private static RequestMatcher staticPathMatchers() {
        return new OrRequestMatcher(Arrays.stream(STATIC_PATHS)
                .map(path -> (RequestMatcher) PathPatternRequestMatcher.withDefaults().matcher(path)).toList());
    }

    @Bean
    @Order(2)
    @Profile("!demo")
    public SecurityFilterChain appFilterChain(HttpSecurity http, PersistentTokenBasedRememberMeServices rememberMe,
                                              SessionRegistry sessionRegistry, RateLimiter rateLimiter,
                                              UserRepository users, Clock clock,
                                              DefaultCategoriesOnSignIn onSignIn) throws Exception {
        common(http);
        LoginOutcomeHandlers outcomes = new LoginOutcomeHandlers(rateLimiter, users, clock, onSignIn);
        HiddenAdminHandlers hiddenAdmin = new HiddenAdminHandlers();
        RequestMatcher adminPaths = PathPatternRequestMatcher.withDefaults().matcher(ADMIN_PATHS);
        http.authorizeHttpRequests(requests -> requests
                        .requestMatchers(PUBLIC_PATHS).permitAll()
                        // The public landing page (LandingController); a signed-in user is sent on to the dashboard.
                        // Production chain only: the demo signs every visitor in, so its "/" stays the dashboard.
                        .requestMatchers(LANDING_PATH).permitAll()
                        // The privacy notice (PrivacyController): exactly this path, readable before signing up.
                        .requestMatchers(PrivacyController.PATH).permitAll()
                        // The "Quiero usarla" form (ContactController), GET and POST; CSRF still applies.
                        .requestMatchers(ContactController.PATH).permitAll()
                        // The internal forward that renders the ordinary 404 page for the hidden admin area.
                        .requestMatchers(new AndRequestMatcher(new DispatcherTypeRequestMatcher(DispatcherType.FORWARD),
                                PathPatternRequestMatcher.withDefaults().matcher(HiddenAdminHandlers.UNMAPPED_PATH)))
                                .permitAll()
                        // Admin only; everyone else (anonymous included) is answered 404, see HiddenAdminHandlers.
                        .requestMatchers(ADMIN_PATHS).hasRole("ADMIN")
                        .anyRequest().authenticated())
                // Explicit handlers, because with a single registered default Spring would apply it to EVERY
                // path (and with several it falls back to the first): /admin/** is answered 404, everything
                // else keeps the login redirect and the plain 403.
                .exceptionHandling(handling -> handling
                        .authenticationEntryPoint(entryPoint(hiddenAdmin, adminPaths))
                        .accessDeniedHandler(deniedHandler(hiddenAdmin, adminPaths)))
                .formLogin(form -> form
                        .loginPage("/login")
                        .usernameParameter("email")
                        .successHandler(outcomes.success("/dashboard"))
                        .failureHandler(outcomes.failure()))
                .logout(logout -> logout.logoutUrl("/logout").logoutSuccessUrl("/login?logout"))
                .rememberMe(remember -> remember.rememberMeServices(rememberMe).key(rememberMe.getKey()))
                .sessionManagement(sessions -> sessions
                        .sessionFixation(fixation -> fixation.changeSessionId())
                        .sessionConcurrency(concurrency -> concurrency
                                .maximumSessions(-1)
                                // A revoked (expired) session is sent to the login page, not shown a bare text reply.
                                .expiredUrl("/login")
                                .sessionRegistry(sessionRegistry)))
                .addFilterBefore(new LoginThrottleFilter(rateLimiter), UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }

    private static AuthenticationEntryPoint entryPoint(HiddenAdminHandlers hiddenAdmin, RequestMatcher adminPaths) {
        LinkedHashMap<RequestMatcher, AuthenticationEntryPoint> byPath = new LinkedHashMap<>();
        byPath.put(adminPaths, hiddenAdmin);
        DelegatingAuthenticationEntryPoint delegating = new DelegatingAuthenticationEntryPoint(byPath);
        delegating.setDefaultEntryPoint(new LoginUrlAuthenticationEntryPoint("/login"));
        return delegating;
    }

    private static AccessDeniedHandler deniedHandler(HiddenAdminHandlers hiddenAdmin, RequestMatcher adminPaths) {
        LinkedHashMap<RequestMatcher, AccessDeniedHandler> byPath = new LinkedHashMap<>();
        byPath.put(adminPaths, hiddenAdmin);
        return new RequestMatcherDelegatingAccessDeniedHandler(byPath, new AccessDeniedHandlerImpl());
    }

    /**
     * Demo chain: no form login, remember-me or logout. {@link DemoAutoLoginFilter}
     * signs every request in as the seeded demo user before anonymous handling,
     * so the usual authorization and CSRF still apply. The filter is created
     * here with {@code new} and is deliberately not a bean (see its javadoc).
     */
    @Bean
    @Profile("demo")
    public SecurityFilterChain demoFilterChain(HttpSecurity http, UserRepository users) throws Exception {
        common(http);
        http.authorizeHttpRequests(requests -> requests
                        .requestMatchers(PUBLIC_PATHS).permitAll()
                        .requestMatchers(STATIC_PATHS).permitAll()
                        .anyRequest().authenticated())
                .addFilterBefore(new DemoAutoLoginFilter(demoUserSupplier(users)), AnonymousAuthenticationFilter.class);
        return http.build();
    }

    /** Looks the demo user up once; fails closed if the bootstrap did not create it. */
    private static Supplier<AppUserPrincipal> demoUserSupplier(UserRepository users) {
        AtomicReference<AppUserPrincipal> cached = new AtomicReference<>();
        return () -> {
            AppUserPrincipal principal = cached.get();
            if (principal == null) {
                principal = users.findByEmail(UserBootstrap.DEMO_EMAIL).map(AppUserPrincipal::from)
                        .orElseThrow(() -> new IllegalStateException("The demo user has not been created"));
                cached.set(principal);
            }
            return principal;
        };
    }

    /**
     * Everything is served by the app itself (Chart.js is vendored, no CDN), with
     * no inline scripts, styles or data: images.
     */
    static final String CONTENT_SECURITY_POLICY = "default-src 'self'; script-src 'self'; style-src 'self'; "
            + "img-src 'self'; font-src 'self'; connect-src 'self'; manifest-src 'self'; object-src 'none'; "
            + "base-uri 'self'; form-action 'self'; frame-ancestors 'none'";

    /**
     * The app is the single owner of these headers: nginx must not add them too,
     * or browsers see each one twice (deploy/nginx/check.sh guards that). HSTS is
     * written on secure requests only, which behind nginx means X-Forwarded-Proto
     * https (forward-headers-strategy). No includeSubDomains or preload: other
     * omnigestion.app sites must not be forced onto HTTPS by this one.
     */
    private static void common(HttpSecurity http) throws Exception {
        http.headers(headers -> headers
                .contentTypeOptions(Customizer.withDefaults())
                .frameOptions(frames -> frames.deny())
                .httpStrictTransportSecurity(hsts -> hsts
                        .maxAgeInSeconds(Duration.ofDays(365).toSeconds())
                        .includeSubDomains(false)
                        .preload(false))
                .referrerPolicy(referrer -> referrer.policy(ReferrerPolicy.SAME_ORIGIN))
                .contentSecurityPolicy(csp -> csp.policyDirectives(CONTENT_SECURITY_POLICY)));
    }
}
