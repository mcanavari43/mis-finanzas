package com.misfinanzas.expensetracker.config;

import com.misfinanzas.expensetracker.admin.AdminAccountService;
import com.misfinanzas.expensetracker.admin.AdminOverviewService;
import com.misfinanzas.expensetracker.repository.AccountAuditRepository;
import com.misfinanzas.expensetracker.repository.AccountTokenRepository;
import com.misfinanzas.expensetracker.repository.CategoryBudgetRepository;
import com.misfinanzas.expensetracker.repository.CategoryRepository;
import com.misfinanzas.expensetracker.repository.IngestTokenLookupRepository;
import com.misfinanzas.expensetracker.repository.IngestTokenRepository;
import com.misfinanzas.expensetracker.repository.ContactRequestRepository;
import com.misfinanzas.expensetracker.repository.TransactionRepository;
import com.misfinanzas.expensetracker.repository.TransactionSeriesRepository;
import com.misfinanzas.expensetracker.repository.UserAiSettingsRepository;
import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.security.PasswordPolicy;
import com.misfinanzas.expensetracker.security.RateLimiter;
import com.misfinanzas.expensetracker.security.SecretCipher;
import com.misfinanzas.expensetracker.security.SessionRevoker;
import com.misfinanzas.expensetracker.security.TokenCodec;
import com.misfinanzas.expensetracker.service.AccountAuditRecorder;
import com.misfinanzas.expensetracker.service.AccountTokenService;
import com.misfinanzas.expensetracker.service.AdminResetNoticeService;
import com.misfinanzas.expensetracker.service.AiSettingsService;
import com.misfinanzas.expensetracker.service.BudgetService;
import com.misfinanzas.expensetracker.service.CategoryNormalizer;
import com.misfinanzas.expensetracker.service.CategoryService;
import com.misfinanzas.expensetracker.service.ContactRequestService;
import com.misfinanzas.expensetracker.service.DefaultCurrencyService;
import com.misfinanzas.expensetracker.service.ExpenseIngestService;
import com.misfinanzas.expensetracker.service.EmailComposer;
import com.misfinanzas.expensetracker.service.EmailSender;
import com.misfinanzas.expensetracker.service.EmailVerificationService;
import com.misfinanzas.expensetracker.service.IngestTokenService;
import com.misfinanzas.expensetracker.service.InsightsService;
import com.misfinanzas.expensetracker.service.InvitationEmailService;
import com.misfinanzas.expensetracker.service.OpenRegistrationPolicy;
import com.misfinanzas.expensetracker.service.PasswordChangeService;
import com.misfinanzas.expensetracker.service.PasswordChangedNoticeService;
import com.misfinanzas.expensetracker.service.PasswordResetRequestService;
import com.misfinanzas.expensetracker.service.PasswordResetService;
import com.misfinanzas.expensetracker.service.PublicBaseUrl;
import com.misfinanzas.expensetracker.service.RegistrationService;
import com.misfinanzas.expensetracker.service.SignUpVerification;
import com.misfinanzas.expensetracker.service.TransactionService;
import com.misfinanzas.expensetracker.web.AnalyticsSettings;
import com.misfinanzas.expensetracker.web.ViewerZoneResolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.MessageSource;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.thymeleaf.TemplateEngine;

import java.time.Clock;
import java.time.Duration;
import java.util.Arrays;

/**
 * Registers the plain (non-annotated) application services as Spring beans.
 *
 * <p>{@link CategoryNormalizer} and {@link TransactionService} are
 * deliberately framework-agnostic classes (constructor injection only, no
 * {@code @Service} annotation) so they stay easily unit-testable with plain
 * Mockito, as established in PR3. This configuration is the only place that
 * wires them into the Spring context for the web layer to consume.
 */
@Configuration
public class ServiceConfig {

    private static final Logger log = LoggerFactory.getLogger(ServiceConfig.class);

    /** The application clock; tests pin it to make "current month" logic deterministic. */
    @Bean
    public Clock clock() {
        return Clock.systemDefaultZone();
    }

    @Bean
    public CategoryNormalizer categoryNormalizer(CategoryRepository categoryRepository) {
        return new CategoryNormalizer(categoryRepository);
    }

    /** The Categories page: create, rename, merge and delete. */
    @Bean
    public CategoryService categoryService(CategoryRepository categoryRepository, CategoryNormalizer categoryNormalizer,
                                           TransactionRepository transactionRepository,
                                           CategoryBudgetRepository budgetRepository,
                                           PlatformTransactionManager transactionManager, Clock clock) {
        return new CategoryService(categoryRepository, categoryNormalizer, transactionRepository, budgetRepository,
                transactionManager, clock);
    }

    @Bean
    public BudgetService budgetService(CategoryBudgetRepository budgetRepository,
                                       CategoryRepository categoryRepository,
                                       PlatformTransactionManager transactionManager) {
        return new BudgetService(budgetRepository, categoryRepository, transactionManager);
    }

    /**
     * {@code insights.discretionary-categories}: category names (matched by
     * normalized key) that the insights may suggest cutting back on: the
     * discretionary default categories of both languages. Essentials such as
     * Vivienda, Suministros, Supermercado or Salud are deliberately left out of the default.
     */
    @Bean
    public InsightsService insightsService(TransactionRepository transactionRepository,
                                           CategoryBudgetRepository budgetRepository,
                                           @Value("${insights.discretionary-categories:"
                                                   + "Restaurantes,Ocio,Ropa,Suscripciones,"
                                                   + "Ristoranti,Svago,Abbigliamento,Abbonamenti}") String discretionary) {
        return new InsightsService(transactionRepository, budgetRepository, Arrays.asList(discretionary.split(",")));
    }

    @Bean
    public TransactionService transactionService(TransactionRepository transactionRepository,
                                                  CategoryNormalizer categoryNormalizer,
                                                  TransactionSeriesRepository seriesRepository,
                                                  PlatformTransactionManager transactionManager) {
        return new TransactionService(transactionRepository, categoryNormalizer, seriesRepository,
                transactionManager);
    }

    /** Per-user AI keys. */
    @Bean
    public AiSettingsService aiSettingsService(UserAiSettingsRepository repository, SecretCipher cipher,
                                               Clock clock) {
        return new AiSettingsService(repository, cipher, clock);
    }

    @Bean
    public DefaultCurrencyService defaultCurrencyService(UserRepository users) {
        return new DefaultCurrencyService(users);
    }

    /**
     * Ingest tokens. A token without a usable zone gets {@code app.default-zone}, validated here with the same
     * fail-fast as the web layer.
     */
    @Bean
    public IngestTokenService ingestTokenService(IngestTokenRepository tokens, IngestTokenLookupRepository lookup,
                                                 UserRepository users, TokenCodec codec,
                                                 PlatformTransactionManager transactionManager, Clock clock,
                                                 @Value("${app.default-zone:Europe/Rome}") String defaultZone) {
        return new IngestTokenService(tokens, lookup, users, codec, transactionManager, clock,
                ViewerZoneResolver.withDefault(defaultZone).defaultZone());
    }

    /** Stores the expenses posted to the ingest endpoint, once each. */
    @Bean
    public ExpenseIngestService expenseIngestService(TransactionService transactionService,
                                                     TransactionRepository transactionRepository,
                                                     IngestTokenRepository tokens, UserRepository users,
                                                     CategoryNormalizer categoryNormalizer,
                                                     DefaultCurrencyService defaultCurrencyService,
                                                     PlatformTransactionManager transactionManager, Clock clock) {
        return new ExpenseIngestService(transactionService, transactionRepository, tokens, users, categoryNormalizer,
                defaultCurrencyService, transactionManager, clock);
    }

    /** The one writer of the audit trail, shared by the admin panel, registration, password reset and the contact form. */
    @Bean
    public AccountAuditRecorder accountAuditRecorder(AccountAuditRepository audit, Clock clock) {
        return new AccountAuditRecorder(audit, clock);
    }

    @Bean
    public TokenCodec tokenCodec() {
        return new TokenCodec();
    }

    /**
     * Invitations live {@code app.tokens.invitation-ttl} (48 hours by default) and password-reset links
     * {@code app.tokens.reset-ttl} (24 hours), email-verification links {@code app.tokens.verification-ttl}
     * (24 hours). None may exceed 48 hours: startup fails otherwise.
     */
    @Bean
    public AccountTokenService accountTokenService(AccountTokenRepository repository, TokenCodec codec, Clock clock,
                                                   @Value("${app.tokens.invitation-ttl:48h}") Duration invitationTtl,
                                                   @Value("${app.tokens.reset-ttl:24h}") Duration resetTtl,
                                                   @Value("${app.tokens.verification-ttl:24h}") Duration verificationTtl) {
        return new AccountTokenService(repository, codec, clock, invitationTtl, resetTtl, verificationTtl);
    }

    @Bean
    public PasswordPolicy passwordPolicy() {
        return PasswordPolicy.bundled();
    }

    /** {@code app.registration.*}: public sign-up switch (off by default) and its abuse caps. */
    @Bean
    public OpenRegistrationPolicy openRegistrationPolicy(
            @Value("${app.registration.open:false}") boolean open,
            @Value("${app.registration.max-per-ip-per-day:3}") int maxPerIpPerDay,
            @Value("${app.registration.max-per-day:50}") int maxPerDay) {
        return new OpenRegistrationPolicy(open, maxPerIpPerDay, maxPerDay);
    }

    /**
     * Starts email verification for a public sign-up. A no-op until email verification (#183) is merged.
     * TODO(#183): replace with {@code return emailVerificationService::startVerification;}
     */
    @Bean
    public SignUpVerification signUpVerification() {
        return SignUpVerification.none();
    }

    /** Sign-up by invitation, and without one while {@code app.registration.open} is on. */
    @Bean
    public RegistrationService registrationService(AccountTokenService tokens, UserRepository users,
                                                   PasswordEncoder encoder, PasswordPolicy policy,
                                                   PlatformTransactionManager transactionManager, Clock clock,
                                                   CategoryNormalizer categoryNormalizer,
                                                   AccountAuditRecorder audit, OpenRegistrationPolicy openPolicy,
                                                   SignUpVerification verification) {
        return new RegistrationService(tokens, users, encoder, policy, transactionManager, clock, categoryNormalizer,
                audit, openPolicy, verification);
    }

    /**
     * The "your password was reset with an admin link" notice stays visible for
     * {@code app.password-reset-notice-window} (two hours by default) after the reset.
     */
    @Bean
    public AdminResetNoticeService adminResetNoticeService(UserRepository users, Clock clock,
                                                           @Value("${app.password-reset-notice-window:2h}") Duration window) {
        return new AdminResetNoticeService(users, clock, window);
    }

    /** Changing one's own password; also the second half of a reset-link redemption. */
    @Bean
    public PasswordChangeService passwordChangeService(UserRepository users, AccountTokenService tokens,
                                                       PasswordEncoder encoder, PasswordPolicy policy,
                                                       SessionRevoker sessionRevoker, RateLimiter limiter,
                                                       PlatformTransactionManager transactionManager, Clock clock) {
        return new PasswordChangeService(users, tokens, encoder, policy, sessionRevoker, limiter,
                transactionManager, clock);
    }

    /** Redemption of an admin-issued reset link. */
    @Bean
    public PasswordResetService passwordResetService(AccountTokenService tokens, UserRepository users,
                                                     PasswordChangeService passwordChange,
                                                     AccountAuditRecorder audit) {
        return new PasswordResetService(tokens, users, passwordChange, audit);
    }

    /**
     * The emails sent behind a request: "forgot password" and the password-changed notice. The work (lookup, token,
     * SMTP) runs on a small dedicated pool so the page answers at once, for known and unknown addresses alike and
     * whatever the mail server's speed; when the queue is full a task is dropped with a rate-limited warning (the
     * per-address and per-email limits in front of it keep that from happening in practice). Defining an
     * {@code Executor} makes Boot skip its default {@code applicationTaskExecutor}, which nothing here uses.
     */
    @Bean(destroyMethod = "shutdown")
    public ThreadPoolTaskExecutor mailExecutor(Clock clock) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setThreadNamePrefix("mail-");
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(2);
        executor.setQueueCapacity(50);
        executor.setRejectedExecutionHandler(new DroppedTaskWarner(clock, log::warn));
        return executor;
    }

    /** The validated public address of this instance, for the links and the logo of the emails. */
    @Bean
    public PublicBaseUrl publicBaseUrl(Environment environment, @Value("${app.public-base-url:}") String configured) {
        return PublicBaseUrl.of(configured, environment.acceptsProfiles(Profiles.of("prod")));
    }

    /**
     * The self-hosted analytics endpoint. Both values empty (the default) means analytics is off and the app is
     * unchanged; exactly one set aborts startup. See deploy/README.md, section 13.15.
     */
    @Bean
    public AnalyticsSettings analyticsSettings(PublicBaseUrl publicBaseUrl,
                                               @Value("${app.analytics.host:}") String host,
                                               @Value("${app.analytics.website-id:}") String websiteId) {
        return AnalyticsSettings.of(host, websiteId, publicBaseUrl.host());
    }

    /** Lays every email out in the shared HTML layout and builds its plain-text twin. */
    @Bean
    public EmailComposer emailComposer(MessageSource messages, TemplateEngine templateEngine, PublicBaseUrl baseUrl) {
        return new EmailComposer(messages, templateEngine, baseUrl);
    }

    @Bean
    public PasswordResetRequestService passwordResetRequestService(UserRepository users, AccountTokenService tokens,
                                                                   AccountAuditRecorder audit, EmailSender emails,
                                                                   MessageSource messages, EmailComposer composer,
                                                                   PublicBaseUrl baseUrl,
                                                                   PlatformTransactionManager transactionManager,
                                                                   Clock clock,
                                                                   ThreadPoolTaskExecutor mailExecutor) {
        return new PasswordResetRequestService(users, tokens, audit, emails, messages, composer, baseUrl,
                transactionManager, clock, mailExecutor);
    }

    /** Email verification for open sign-up (issue #183): the link, its resend limit and the banner. */
    @Bean
    public EmailVerificationService emailVerificationService(UserRepository users, AccountTokenService tokens,
                                                             EmailSender emails, MessageSource messages,
                                                             EmailComposer composer, PublicBaseUrl baseUrl,
                                                             PlatformTransactionManager transactionManager,
                                                             Clock clock, ThreadPoolTaskExecutor mailExecutor) {
        return new EmailVerificationService(users, tokens, emails, messages, composer, baseUrl, transactionManager,
                clock, mailExecutor);
    }

    /** The email that tells an account its password changed. */
    @Bean
    public PasswordChangedNoticeService passwordChangedNoticeService(UserRepository users, EmailSender emails,
                                                                     MessageSource messages, EmailComposer composer,
                                                                     PublicBaseUrl baseUrl, Clock clock,
                                                                     @Value("${app.default-zone:Europe/Rome}") String zone,
                                                                     ThreadPoolTaskExecutor mailExecutor) {
        return new PasswordChangedNoticeService(users, emails, messages, composer, baseUrl, clock, zone,
                mailExecutor);
    }

    /** The invitation email the admin sends from the link card. */
    @Bean
    public InvitationEmailService invitationEmailService(EmailSender emails, MessageSource messages,
                                                         EmailComposer composer, Clock clock) {
        return new InvitationEmailService(emails, messages, composer, clock);
    }

    /** The "Quiero usarla" requests. */
    @Bean
    public ContactRequestService contactRequestService(ContactRequestRepository requests,
                                                       AccountTokenRepository tokens, AccountAuditRecorder audit,
                                                       Clock clock) {
        return new ContactRequestService(requests, tokens, audit, clock);
    }

    /**
     * Account administration. Invitation and reset links are built from {@code app.public-base-url},
     * never from the request, so a forged Host header cannot redirect them. There is no default: startup
     * fails if it is missing, not an absolute URL, or plain http for anything but localhost (and under the
     * prod profile it must be https).
     */
    @Bean
    public AdminAccountService adminAccountService(UserRepository users, AccountTokenService tokens,
                                                   AccountAuditRepository audit, AccountAuditRecorder recorder,
                                                   ContactRequestService contactRequests,
                                                   SessionRevoker sessionRevoker,
                                                   PlatformTransactionManager transactionManager,
                                                   Environment environment,
                                                   @Value("${app.public-base-url:}") String publicBaseUrl) {
        boolean prod = environment.acceptsProfiles(Profiles.of("prod"));
        return new AdminAccountService(users, tokens, audit, recorder, contactRequests, sessionRevoker,
                transactionManager, publicBaseUrl, prod);
    }

    /** The numbers on the admin home page: aggregates over accounts, tokens, requests and the audit trail. */
    @Bean
    public AdminOverviewService adminOverviewService(UserRepository users, AccountTokenRepository tokens,
                                                     AccountTokenService tokenService,
                                                     ContactRequestService contactRequests,
                                                     AdminAccountService accounts, Clock clock) {
        return new AdminOverviewService(users, tokens, tokenService, contactRequests, accounts, clock);
    }
}
