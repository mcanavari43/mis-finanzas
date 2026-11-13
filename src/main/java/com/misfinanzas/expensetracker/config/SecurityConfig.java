package com.misfinanzas.expensetracker.config;

import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.security.AppUserDetailsService;
import com.misfinanzas.expensetracker.security.AdminOnlyAccess;
import com.misfinanzas.expensetracker.security.DefaultCategoriesOnLanguageSwitch;
import com.misfinanzas.expensetracker.security.DefaultCategoriesOnSignIn;
import com.misfinanzas.expensetracker.security.HiddenAdminHandlers;
import com.misfinanzas.expensetracker.security.IngestBearerAuthenticationFilter;
import com.misfinanzas.expensetracker.security.IngestJsonErrors;
import com.misfinanzas.expensetracker.security.IngestThrottle;
import com.misfinanzas.expensetracker.security.LoginOutcomeHandlers;
import com.misfinanzas.expensetracker.security.LoginThrottleFilter;
import com.misfinanzas.expensetracker.security.RateLimiter;
import com.misfinanzas.expensetracker.security.RegistrationSignIn;
import com.misfinanzas.expensetracker.security.SessionRevoker;
import com.misfinanzas.expensetracker.security.SignInAwareRememberMeServices;
import com.misfinanzas.expensetracker.service.CategoryService;
import com.misfinanzas.expensetracker.service.EmailVerificationService;
import com.misfinanzas.expensetracker.service.IngestTokenService;
import com.misfinanzas.expensetracker.security.SlidingWindowRateLimiter;
import com.misfinanzas.expensetracker.web.AnalyticsSettings;
import com.misfinanzas.expensetracker.web.ContactController;
import com.misfinanzas.expensetracker.web.ForgotPasswordController;
import com.misfinanzas.expensetracker.web.PrivacyController;
import jakarta.servlet.DispatcherType;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.server.CookieSameSiteSupplier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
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
import org.springframework.security.web.context.RequestAttributeSecurityContextRepository;
import org.springframework.security.web.authentication.www.BasicAuthenticationFilter;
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
import java.util.stream.Stream;

/**
 * Authentication: form login by email, CSRF tokens, DB-backed remember-me and a session registry, plus a
 * separate chain for the static files of the PWA shell. Both share {@link #common}.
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

    private static final String INGEST_PATHS = "/api/ingest/**";

    /** Exactly the bare domain: {@code /} with nothing after it. */
    private static final String LANDING_PATH = "/";

    private static final String[] PUBLIC_PATHS = {
            "/login", "/register", "/register/**", "/reset", "/reset/**", "/error", "/locale/**",
            // Exactly the verification link (EmailVerificationController); /verify-email/resend needs a session.
            EmailVerificationService.VERIFY_PATH,
            "/actuator/health", "/actuator/health/**"
    };

    /**
     * Static files of the PWA shell: served by {@link #staticAssetsFilterChain}. That chain
     * is permitAll, so never map a controller under these prefixes.
     */
    private static final String[] STATIC_PATHS = {"/css/**", "/js/**", "/icons/**", "/landing/**", "/manifest.webmanifest"};

    /**
     * The only paths a signed-in ADMIN may open (see {@link AdminOnlyAccess}); every other page, finance or not
     * yet written, sends them to the administration home. Settings are open for the password form, never for the
     * receipt-reading key or the default currency; /locale/** is the ES/IT switch.
     */
    static final AdminOnlyAccess ADMIN_ACCESS = new AdminOnlyAccess(Stream.of(
            Stream.of(ADMIN_PATHS, "/settings", "/settings/password", "/logout", PrivacyController.PATH,
                    ContactController.PATH, ForgotPasswordController.PATH),
            Arrays.stream(PUBLIC_PATHS), Arrays.stream(STATIC_PATHS)).flatMap(paths -> paths).toList());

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

    /** Signs a just-registered account in, as a form login would (see {@link RegistrationSignIn}). */
    @Bean
    public RegistrationSignIn registrationSignIn(UserDetailsService userDetailsService, SessionRegistry sessionRegistry,
                                                 UserRepository users, Clock clock) {
        return new RegistrationSignIn(userDetailsService, sessionRegistry, users, clock);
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
    public RateLimiter rateLimiter(Clock clock) {
        return new SlidingWindowRateLimiter(clock, SlidingWindowRateLimiter.DEFAULT_MAX_KEYS);
    }

    @Bean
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
    public SessionRevoker sessionRevoker(SessionRegistry sessionRegistry, PersistentTokenRepository tokens) {
        return new SessionRevoker(sessionRegistry, tokens);
    }

    /**
     * Runs on form login and on remember-me sign-in: an account without categories gets the default ones.
     */
    @Bean
    public DefaultCategoriesOnSignIn defaultCategoriesOnSignIn(CategoryService categoryService,
                                                               LocaleResolver localeResolver) {
        return new DefaultCategoriesOnSignIn(categoryService, localeResolver);
    }

    /**
     * Runs when the ES/IT switch changes the language: the signed-in account's default categories follow it.
     */
    @Bean
    public DefaultCategoriesOnLanguageSwitch defaultCategoriesOnLanguageSwitch(CategoryService categoryService) {
        return new DefaultCategoriesOnLanguageSwitch(categoryService);
    }

    @Bean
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

    /** The limits of the ingest endpoint, a bean so the integration tests can reset them. */
    @Bean
    public IngestThrottle ingestThrottle(Clock clock) {
        return new IngestThrottle(clock);
    }

    /**
     * The ingest API ({@code /api/ingest/**}), called by a phone shortcut rather than a browser: no session, no CSRF
     * (the bearer token is the credential, and a browser never attaches it by itself), no cookies, no remember-me, no
     * redirects. An unauthenticated request is a JSON 401. The matcher covers the bare {@code /api/ingest} too, and is
     * as case-sensitive as the app chain's, so a different case falls to the app chain and its login redirect.
     */
    @Bean
    @Order(0)
    public SecurityFilterChain ingestFilterChain(HttpSecurity http, IngestTokenService tokens,
                                                 IngestThrottle throttle) throws Exception {
        common(http, CONTENT_SECURITY_POLICY);
        http.securityMatcher(PathPatternRequestMatcher.withDefaults().matcher(INGEST_PATHS))
                .authorizeHttpRequests(requests -> requests.anyRequest().authenticated())
                .csrf(csrf -> csrf.disable())
                .sessionManagement(sessions -> sessions.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .securityContext(context -> context.securityContextRepository(new RequestAttributeSecurityContextRepository()))
                .requestCache(cache -> cache.disable())
                .exceptionHandling(handling -> handling.authenticationEntryPoint(IngestJsonErrors::unauthorized))
                .addFilterAt(new IngestBearerAuthenticationFilter(tokens, throttle), BasicAuthenticationFilter.class);
        return http.build();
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
    public SecurityFilterChain staticAssetsFilterChain(HttpSecurity http, AnalyticsSettings analytics) throws Exception {
        common(http, contentSecurityPolicy(analytics));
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
    public SecurityFilterChain appFilterChain(HttpSecurity http, PersistentTokenBasedRememberMeServices rememberMe,
                                              SessionRegistry sessionRegistry, RateLimiter rateLimiter,
                                              UserRepository users, Clock clock,
                                              DefaultCategoriesOnSignIn onSignIn,
                                              AnalyticsSettings analytics) throws Exception {
        common(http, contentSecurityPolicy(analytics));
        LoginOutcomeHandlers outcomes = new LoginOutcomeHandlers(rateLimiter, users, clock, onSignIn);
        HiddenAdminHandlers hiddenAdmin = new HiddenAdminHandlers();
        RequestMatcher adminPaths = PathPatternRequestMatcher.withDefaults().matcher(ADMIN_PATHS);
        http.authorizeHttpRequests(requests -> requests
                        .requestMatchers(PUBLIC_PATHS).permitAll()
                        // The public landing page (LandingController); a signed-in user is sent on to the dashboard.
                        .requestMatchers(LANDING_PATH).permitAll()
                        // The privacy notice (PrivacyController): exactly this path, readable before signing up.
                        .requestMatchers(PrivacyController.PATH).permitAll()
                        // The "Quiero usarla" form (ContactController), GET and POST; CSRF still applies.
                        .requestMatchers(ContactController.PATH).permitAll()
                        // "Forgot password" (ForgotPasswordController), GET and POST; CSRF still applies.
                        .requestMatchers(ForgotPasswordController.PATH).permitAll()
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
                        .successHandler(outcomes.success("/dashboard", ADMIN_ACCESS))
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
                .addFilterBefore(new LoginThrottleFilter(rateLimiter), UsernamePasswordAuthenticationFilter.class)
                // After remember-me has restored the account, before the authorization decision.
                .addFilterAfter(ADMIN_ACCESS.filter(), AnonymousAuthenticationFilter.class);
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
     * Everything is served by the app itself (Chart.js is vendored, no CDN), with
     * no inline scripts, styles or data: images.
     */
    static final String CONTENT_SECURITY_POLICY = "default-src 'self'; script-src 'self'; style-src 'self'; "
            + "img-src 'self'; font-src 'self'; connect-src 'self'; manifest-src 'self'; object-src 'none'; "
            + "base-uri 'self'; form-action 'self'; frame-ancestors 'none'";

    /**
     * The policy of the running app. Without analytics it is {@link #CONTENT_SECURITY_POLICY} itself, byte for
     * byte; with it, the validated analytics origin is added to {@code script-src} and {@code connect-src} and
     * nowhere else: no inline script and no {@code unsafe-*} source.
     */
    static String contentSecurityPolicy(AnalyticsSettings analytics) {
        if (!analytics.enabled()) {
            return CONTENT_SECURITY_POLICY;
        }
        return CONTENT_SECURITY_POLICY
                .replace("script-src 'self';", "script-src 'self' " + analytics.origin() + ";")
                .replace("connect-src 'self';", "connect-src 'self' " + analytics.origin() + ";");
    }

    /**
     * The app is the single owner of these headers: nginx must not add them too,
     * or browsers see each one twice (deploy/nginx/check.sh guards that). HSTS is
     * written on secure requests only, which behind nginx means X-Forwarded-Proto
     * https (forward-headers-strategy). No includeSubDomains or preload: other
     * omnigestion.app sites must not be forced onto HTTPS by this one.
     */
    private static void common(HttpSecurity http, String contentSecurityPolicy) throws Exception {
        http.headers(headers -> headers
                .contentTypeOptions(Customizer.withDefaults())
                .frameOptions(frames -> frames.deny())
                .httpStrictTransportSecurity(hsts -> hsts
                        .maxAgeInSeconds(Duration.ofDays(365).toSeconds())
                        .includeSubDomains(false)
                        .preload(false))
                .referrerPolicy(referrer -> referrer.policy(ReferrerPolicy.SAME_ORIGIN))
                .contentSecurityPolicy(csp -> csp.policyDirectives(contentSecurityPolicy)));
    }
}
