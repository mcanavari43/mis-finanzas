package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.domain.AccountToken;
import com.misfinanzas.expensetracker.domain.TokenPurpose;
import com.misfinanzas.expensetracker.domain.User;
import com.misfinanzas.expensetracker.domain.UserRole;
import com.misfinanzas.expensetracker.repository.AccountTokenRepository;
import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.security.PasswordPolicy;
import com.misfinanzas.expensetracker.security.TokenCodec;
import com.misfinanzas.expensetracker.support.Owners;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * Registration against the real schema, with no surrounding test transaction, so the
 * commit and the rollback the service performs are the real ones.
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:RegistrationServiceTest;MODE=PostgreSQL;"
        + "DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1")
class RegistrationServiceTest {

    private static final String PASSWORD = "correct-horse-battery";

    @Autowired
    private RegistrationService registration;

    @Autowired
    private AccountTokenRepository tokens;

    @Autowired
    private UserRepository users;

    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean
    private PasswordEncoder encoder;

    @Autowired
    private JdbcTemplate jdbc;

    private long admin;

    @BeforeEach
    void createAdmin() {
        cleanUp();
        admin = Owners.create(users, "admin@example.com");
    }

    @AfterEach
    void cleanUp() {
        jdbc.update("DELETE FROM account_audit");
        jdbc.update("DELETE FROM account_token");
        jdbc.update("DELETE FROM categories");
        jdbc.update("DELETE FROM users");
    }

    private String issue(Instant expiresAt) {
        String raw = new TokenCodec().newToken();
        tokens.save(AccountToken.invitation(TokenCodec.hash(raw), admin, null, Instant.now().minusSeconds(60),
                expiresAt));
        return raw;
    }

    private String issue() {
        return issue(Instant.now().plusSeconds(3600));
    }

    private String issueNoted(String label) {
        String raw = new TokenCodec().newToken();
        tokens.save(AccountToken.invitation(TokenCodec.hash(raw), admin, label, Instant.now().minusSeconds(60),
                Instant.now().plusSeconds(3600)));
        return raw;
    }

    private boolean redeemable(String raw) {
        return tokens.isRedeemable(TokenCodec.hash(raw), TokenPurpose.INVITATION, Instant.now());
    }

    private int userCount() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM users", Integer.class);
    }

    private RegistrationRejectedException rejection(Runnable action) {
        try {
            action.run();
        } catch (RegistrationRejectedException e) {
            return e;
        }
        throw new AssertionError("Expected the registration to be rejected");
    }

    @Test
    void aValidInvitationCreatesAnEnabledUserAndConsumesTheToken() {
        String raw = issue();

        registration.register(raw, "ana@example.com", PASSWORD);

        User created = users.findByEmail("ana@example.com").orElseThrow();
        assertThat(created.getRole()).isEqualTo(UserRole.USER);
        assertThat(created.isEnabled()).isTrue();
        assertThat(encoder.matches(PASSWORD, created.getPasswordHash())).isTrue();
        assertThat(created.getPasswordHash()).doesNotContain(PASSWORD);
        assertThat(redeemable(raw)).isFalse();
        assertThat(tokens.findByTokenHash(TokenCodec.hash(raw)).orElseThrow().getUsedAt()).isNotNull();
    }

    private List<String> categoryNamesOf(String email) {
        return jdbc.queryForList("SELECT c.display_name FROM categories c JOIN users u ON u.id = c.user_id"
                + " WHERE u.email = ? ORDER BY c.id", String.class, email);
    }

    @Test
    void aNewAccountGetsTheDefaultCategoriesInTheLanguageOfTheRequest() {
        registration.register(issue(), "ana@example.com", PASSWORD, java.util.Locale.forLanguageTag("es-ES"));
        registration.register(issue(), "bea@example.com", PASSWORD, java.util.Locale.ITALIAN);

        assertThat(categoryNamesOf("ana@example.com"))
                .isEqualTo(DefaultCategories.namesFor(java.util.Locale.forLanguageTag("es")));
        assertThat(categoryNamesOf("bea@example.com")).isEqualTo(DefaultCategories.namesFor(java.util.Locale.ITALIAN));
        assertThat(categoryNamesOf("admin@example.com")).as("existing accounts are not touched").isEmpty();
        assertThat(jdbc.queryForList("SELECT c.color_slot FROM categories c JOIN users u ON u.id = c.user_id"
                + " WHERE u.email = 'bea@example.com' ORDER BY c.id", Integer.class))
                .as("the twelve defaults get twelve distinct colours")
                .containsExactly(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12);
    }

    @Test
    void aRejectedRegistrationSeedsNothing() {
        String raw = issue();
        registration.register(raw, "ana@example.com", PASSWORD);

        rejection(() -> registration.register(raw, "ben@example.com", PASSWORD, java.util.Locale.ITALIAN));

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM categories", Integer.class)).isEqualTo(12);
    }

    @Test
    void registeringAuditsInvitationUsedWithTheNewUserAsActorAndAReferenceToTheInvitation() {
        String raw = issueNoted("Ana");
        long invitation = tokens.findByTokenHash(TokenCodec.hash(raw)).orElseThrow().getId();

        registration.register(raw, "ana@example.com", PASSWORD);

        long ana = users.findByEmail("ana@example.com").orElseThrow().getId();
        assertThat(jdbc.queryForList("SELECT action || '|' || actor_user_id || '|' || detail FROM account_audit",
                String.class)).containsExactly("INVITATION_USED|" + ana + "|invitation:" + invitation);
        assertThat(jdbc.queryForList("SELECT target_user_id FROM account_audit", Long.class)).containsOnlyNulls();
    }

    @Test
    void theNoteIsNeverCopiedIntoTheAuditEntry() {
        String raw = issueNoted("Ana");
        long invitation = tokens.findByTokenHash(TokenCodec.hash(raw)).orElseThrow().getId();
        registration.register(raw, "ana@example.com", PASSWORD);

        assertThat(jdbc.queryForList("SELECT detail FROM account_audit", String.class))
                .containsExactly("invitation:" + invitation);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_audit WHERE action = 'INVITATION_USED'",
                Integer.class)).isEqualTo(1);
    }

    @Test
    void aRejectedRegistrationAuditsNothing() {
        String raw = issueNoted("Ana");
        registration.register(raw, "ana@example.com", PASSWORD);
        jdbc.update("DELETE FROM account_audit");
        String spare = issueNoted("Ben");

        rejection(() -> registration.register(spare, "ana@example.com", PASSWORD));
        rejection(() -> registration.register(raw, "ben@example.com", PASSWORD));
        rejection(() -> registration.register(spare, "not-an-email", PASSWORD));

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_audit", Integer.class)).isZero();
    }

    @Test
    void theEmailIsTrimmedAndLowerCased() {
        registration.register(issue(), "  Ana.Lopez@Example.COM ", PASSWORD);

        assertThat(users.findByEmail("ana.lopez@example.com")).isPresent();
        assertThat(userCount()).isEqualTo(2);
    }

    @Test
    void noRawTokenIsStoredAnywhere() {
        String raw = issue();

        registration.register(raw, "ana@example.com", PASSWORD);

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_token WHERE token_hash = ?", Integer.class, raw))
                .isZero();
        assertThat(jdbc.queryForList("SELECT token_hash FROM account_token", String.class))
                .allSatisfy(hash -> assertThat(hash).hasSize(64).isNotEqualTo(raw));
        assertThat(jdbc.queryForList("SELECT email || password_hash FROM users", String.class))
                .allSatisfy(row -> assertThat(row).doesNotContain(raw));
    }

    @Test
    void aDuplicateEmailIsAFormErrorAndTheTokenStaysUsable() {
        String raw = issue();
        Owners.create(users, "ana@example.com");
        int before = userCount();

        RegistrationRejectedException rejected = rejection(() -> registration.register(raw, "ana@example.com", PASSWORD));

        assertThat(rejected.getField()).isEqualTo("email");
        assertThat(rejected.getMessageKey()).isEqualTo("register.email.taken");
        assertThat(userCount()).isEqualTo(before);
        assertThat(redeemable(raw)).isTrue();
        // ... and the same link then works with a free address.
        registration.register(raw, "ana2@example.com", PASSWORD);
        assertThat(users.findByEmail("ana2@example.com")).isPresent();
    }

    @Test
    void aDuplicateEmailIgnoresCaseAndSurroundingSpaces() {
        String raw = issue();
        Owners.create(users, "ana@example.com");

        RegistrationRejectedException rejected =
                rejection(() -> registration.register(raw, " ANA@Example.com ", PASSWORD));

        assertThat(rejected.getMessageKey()).isEqualTo("register.email.taken");
        assertThat(redeemable(raw)).isTrue();
    }

    @ParameterizedTest
    @CsvSource({
            "short-pw-1,register.password.tooShort",
            "qwerty123456,register.password.common",
            "ana@example.com,register.password.equalsEmail"
    })
    void aPasswordBreakingThePolicyIsRejectedAndTheTokenIsNotConsumed(String password, String expectedKey) {
        String raw = issue();

        RegistrationRejectedException rejected =
                rejection(() -> registration.register(raw, "ana@example.com", password));

        assertThat(rejected.getField()).isEqualTo("password");
        assertThat(rejected.getMessageKey()).isEqualTo(expectedKey);
        assertThat(users.findByEmail("ana@example.com")).isEmpty();
        assertThat(redeemable(raw)).isTrue();
    }

    @Test
    void aPasswordOverTheLengthOrByteLimitIsRejected() {
        String raw = issue();

        assertThat(rejection(() -> registration.register(raw, "ana@example.com", "a1".repeat(33))).getMessageKey())
                .isEqualTo("register.password.tooLong");
        // 40 characters but 80 UTF-8 bytes.
        assertThat(rejection(() -> registration.register(raw, "ana@example.com", "é".repeat(40))).getMessageKey())
                .isEqualTo("register.password.tooLong");
        assertThat(redeemable(raw)).isTrue();
        assertThat(users.findByEmail("ana@example.com")).isEmpty();
    }

    @ParameterizedTest
    @CsvSource(value = {"not-an-email", "two@@example.com", "no spaces@example.com", "ana@", "@example.com", "''"})
    void aMalformedEmailIsRejectedAndTheTokenIsNotConsumed(String email) {
        String raw = issue();

        RegistrationRejectedException rejected = rejection(() -> registration.register(raw, email, PASSWORD));

        assertThat(rejected.getField()).isEqualTo("email");
        assertThat(rejected.getMessageKey()).isEqualTo("register.email.invalid");
        assertThat(redeemable(raw)).isTrue();
        assertThat(userCount()).isEqualTo(1);
    }

    @Test
    void anOverlongEmailIsRejected() {
        String raw = issue();

        assertThat(rejection(() -> registration.register(raw, "a".repeat(250) + "@example.com", PASSWORD))
                .getMessageKey()).isEqualTo("register.email.invalid");
        assertThat(redeemable(raw)).isTrue();
    }

    @Test
    void aMissingEmailOrPasswordIsRejected() {
        String raw = issue();

        assertThat(rejection(() -> registration.register(raw, null, PASSWORD)).getMessageKey())
                .isEqualTo("register.email.invalid");
        assertThat(rejection(() -> registration.register(raw, "ana@example.com", null)).getField())
                .isEqualTo("password");
        assertThat(redeemable(raw)).isTrue();
    }

    @Test
    void anExpiredTokenIsRefusedAndNoUserIsCreated() {
        String raw = issue(Instant.now().minusSeconds(1));

        RegistrationRejectedException rejected = rejection(() -> registration.register(raw, "ana@example.com", PASSWORD));

        assertThat(rejected.getField()).isEqualTo("token");
        assertThat(rejected.getMessageKey()).isEqualTo("register.token.invalid");
        assertThat(userCount()).isEqualTo(1);
    }

    @Test
    void aRevokedTokenIsRefusedAndNoUserIsCreated() {
        String raw = issue();
        long id = tokens.findByTokenHash(TokenCodec.hash(raw)).orElseThrow().getId();
        tokens.revokeInvitation(id, Instant.now());

        assertThat(rejection(() -> registration.register(raw, "ana@example.com", PASSWORD)).getField())
                .isEqualTo("token");
        assertThat(userCount()).isEqualTo(1);
    }

    @Test
    void anUnknownOrMissingTokenIsRefusedAndNoUserIsCreated() {
        assertThat(rejection(() -> registration.register("no-such-token", "ana@example.com", PASSWORD)).getField())
                .isEqualTo("token");
        assertThat(rejection(() -> registration.register(null, "ana@example.com", PASSWORD)).getField())
                .isEqualTo("token");
        assertThat(rejection(() -> registration.register("", "ana@example.com", PASSWORD)).getField())
                .isEqualTo("token");
        assertThat(userCount()).isEqualTo(1);
    }

    @Test
    void aPasswordResetTokenCannotRegisterAnAccount() {
        String raw = new TokenCodec().newToken();
        tokens.save(AccountToken.passwordReset(TokenCodec.hash(raw), admin, admin, Instant.now().minusSeconds(60),
                Instant.now().plusSeconds(3600)));

        assertThat(rejection(() -> registration.register(raw, "ana@example.com", PASSWORD)).getField())
                .isEqualTo("token");
        assertThat(userCount()).isEqualTo(1);
    }

    @Test
    void aUsedTokenCannotRegisterASecondAccount() {
        String raw = issue();
        registration.register(raw, "ana@example.com", PASSWORD);

        assertThat(rejection(() -> registration.register(raw, "ben@example.com", PASSWORD)).getField())
                .isEqualTo("token");
        assertThat(users.findByEmail("ben@example.com")).isEmpty();
    }

    @Test
    void simultaneousRegistrationsWithOneTokenCreateExactlyOneUser() throws Exception {
        String raw = issue();
        int racers = 6;
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(racers);
        try {
            List<Future<Boolean>> results = new ArrayList<>();
            for (int i = 0; i < racers; i++) {
                String email = "racer" + i + "@example.com";
                results.add(pool.submit(() -> {
                    start.await();
                    try {
                        registration.register(raw, email, PASSWORD);
                        return true;
                    } catch (RegistrationRejectedException e) {
                        return false;
                    }
                }));
            }
            start.countDown();
            int succeeded = 0;
            for (Future<Boolean> result : results) {
                if (result.get(60, TimeUnit.SECONDS)) {
                    succeeded++;
                }
            }
            assertThat(succeeded).isEqualTo(1);
            assertThat(userCount()).isEqualTo(2);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void rejectionsNeverCarryThePasswordOrTheToken() {
        String raw = issue();
        RegistrationRejectedException rejected =
                rejection(() -> registration.register(raw, "ana@example.com", "short-pw-1"));

        assertThat(rejected.getMessage()).doesNotContain("short-pw-1").doesNotContain(raw);
        assertThatCode(rejected::toString).doesNotThrowAnyException();
        assertThatThrownBy(() -> registration.register("bad", "ana@example.com", PASSWORD))
                .hasMessageNotContaining(PASSWORD).hasMessageNotContaining("bad");
    }

    @Test
    void aRequestWithoutAValidTokenNeverRunsBCrypt() {
        String expired = issue(Instant.now().minusSeconds(1));
        String revoked = issue();
        tokens.revokeInvitation(tokens.findByTokenHash(TokenCodec.hash(revoked)).orElseThrow().getId(), Instant.now());

        for (String raw : new String[] {"no-such-token", null, "", expired, revoked}) {
            assertThat(rejection(() -> registration.register(raw, "ana@example.com", PASSWORD)).getField())
                    .isEqualTo("token");
        }

        verify(encoder, never()).encode(any());
    }

    @Test
    void aValidTokenHashesThePasswordExactlyOnce() {
        registration.register(issue(), "ana@example.com", PASSWORD);

        org.mockito.Mockito.verify(encoder, org.mockito.Mockito.times(1)).encode(PASSWORD);
    }

    @Autowired
    private ApplicationContext context;

    /** A service with public sign-up on (the context's own bean keeps the default, closed). */
    private RegistrationService openService(int maxPerDay, SignUpVerification verification) {
        return new RegistrationService(context.getBean(AccountTokenService.class), users, encoder,
                context.getBean(PasswordPolicy.class),
                context.getBean(PlatformTransactionManager.class),
                context.getBean(Clock.class), context.getBean(CategoryNormalizer.class),
                context.getBean(AccountAuditRecorder.class), new OpenRegistrationPolicy(true, 3, maxPerDay),
                verification);
    }

    @Test
    void openSignUpIsRefusedWhileTheSwitchIsOff() {
        assertThat(registration.isOpen()).isFalse();
        assertThatThrownBy(() -> registration.registerOpen("ana@example.com", PASSWORD, Locale.ITALIAN))
                .isInstanceOf(RegistrationRejectedException.class)
                .extracting("field").isEqualTo("token");
        assertThat(users.findByEmail("ana@example.com")).isEmpty();
    }

    @Test
    void openSignUpCreatesTheAccountAndStartsVerificationInsideTheTransaction() {
        List<String> started = new ArrayList<>();
        RegistrationService open = openService(50, (user, locale) -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            assertThat(user.getId()).isNotNull();
            started.add(user.getEmail() + "|" + locale.getLanguage());
        });

        long id = open.registerOpen(" Ana@Example.com ", PASSWORD, Locale.ITALIAN);

        assertThat(users.findById(id)).isPresent();
        assertThat(started).containsExactly("ana@example.com|it");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM categories WHERE user_id = ?", Integer.class, id))
                .isPositive();
    }

    @Test
    void aFailingVerificationStartRollsTheSignUpBack() {
        RegistrationService open = openService(50, (user, locale) -> {
            throw new IllegalStateException("boom");
        });

        assertThatThrownBy(() -> open.registerOpen("ana@example.com", PASSWORD, Locale.ITALIAN))
                .isInstanceOf(IllegalStateException.class);
        assertThat(users.findByEmail("ana@example.com")).isEmpty();
    }

    @Test
    void openSignUpChecksTheFormBeforeTheDailyCapAndTheCapBeforeHashing() {
        RegistrationService open = openService(1, SignUpVerification.none());
        users.saveAndFlush(new User("recent@example.com", "$2a$10$hash", UserRole.USER, Instant.now()));
        clearInvocations(encoder);

        assertThatThrownBy(() -> open.registerOpen("not-an-email", PASSWORD, Locale.ITALIAN))
                .extracting("field").isEqualTo("email");
        assertThatThrownBy(() -> open.registerOpen("ana@example.com", PASSWORD, Locale.ITALIAN))
                .extracting("field").isEqualTo("capacity");
        verify(encoder, never()).encode(any());
    }
}
