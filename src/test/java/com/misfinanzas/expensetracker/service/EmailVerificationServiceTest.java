package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.domain.AccountToken;
import com.misfinanzas.expensetracker.domain.TokenPurpose;
import com.misfinanzas.expensetracker.domain.User;
import com.misfinanzas.expensetracker.domain.UserRole;
import com.misfinanzas.expensetracker.repository.AccountTokenRepository;
import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.security.TokenCodec;
import com.misfinanzas.expensetracker.service.EmailVerificationService.Outcome;
import com.misfinanzas.expensetracker.service.EmailVerificationService.ResendOutcome;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.MessageSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.thymeleaf.TemplateEngine;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Email verification against the real schema, with a clock the test moves: what is stored and sent, when the email
 * leaves (after commit only), the expiry, the outcomes of a link and the resend limit.
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:EmailVerificationServiceTest;MODE=PostgreSQL;"
        + "DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1")
class EmailVerificationServiceTest {

    private static final String BASE_URL = "https://finanzas.example.org";
    private static final Pattern LINK = Pattern.compile(Pattern.quote(BASE_URL) + "/verify-email\\?token=([\\w-]+)");
    private static final Locale ES = Locale.forLanguageTag("es");

    private static final class RecordingSender implements EmailSender {
        final List<OutboundEmail> sent = new ArrayList<>();
        boolean enabled = true;

        @Override
        public boolean enabled() {
            return enabled;
        }

        @Override
        public void send(OutboundEmail email) {
            sent.add(email);
        }
    }

    private static final class MovableClock extends Clock {
        Instant now = Instant.parse("2026-11-13T10:00:00Z");

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }
    }

    @Autowired
    private UserRepository users;

    @Autowired
    private AccountTokenRepository tokenRepository;

    @Autowired
    private MessageSource messages;

    @Autowired
    private TemplateEngine templateEngine;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private JdbcTemplate jdbc;

    private final RecordingSender sender = new RecordingSender();
    private final MovableClock clock = new MovableClock();
    private EmailVerificationService service;
    private User ana;

    @BeforeEach
    void setUp() {
        cleanUp();
        AccountTokenService tokens = new AccountTokenService(tokenRepository, new TokenCodec(), clock,
                Duration.ofHours(48), Duration.ofHours(24), Duration.ofHours(24));
        PublicBaseUrl baseUrl = PublicBaseUrl.of(BASE_URL, true);
        service = new EmailVerificationService(users, tokens, sender, messages,
                new EmailComposer(messages, templateEngine, baseUrl), baseUrl, transactionManager, clock, Runnable::run);
        ana = users.saveAndFlush(User.unverified("ana@example.com", "$2a$10$hash", UserRole.USER, clock.instant()));
    }

    @AfterEach
    void cleanUp() {
        jdbc.update("DELETE FROM account_token");
        jdbc.update("DELETE FROM users");
    }

    private String sentToken(int index) {
        Matcher link = LINK.matcher(sender.sent.get(index).text());
        assertThat(link.find()).as("the email carries a verification link").isTrue();
        return link.group(1);
    }

    private boolean verified() {
        return users.findById(ana.getId()).orElseThrow().isEmailVerified();
    }

    @Test
    void theConstructorCreatesAVerifiedAccountAndTheFactoryAnUnverifiedOne() {
        assertThat(new User("x@example.com", "h", UserRole.USER, clock.instant()).isEmailVerified()).isTrue();
        assertThat(ana.isEmailVerified()).isFalse();
        assertThat(service.isUnverified(ana.getId())).isTrue();
    }

    @Test
    void startingSendsOneSingleUseLinkForTheAccountInItsLanguage() {
        service.startVerification(ana, Locale.ITALIAN);

        assertThat(sender.sent).hasSize(1);
        assertThat(sender.sent.get(0).to()).isEqualTo("ana@example.com");
        assertThat(sender.sent.get(0).subject()).isEqualTo("Conferma la tua email di Mis Finanzas");
        AccountToken token = tokenRepository.findByTokenHash(TokenCodec.hash(sentToken(0))).orElseThrow();
        assertThat(token.getPurpose()).isEqualTo(TokenPurpose.EMAIL_VERIFICATION);
        assertThat(token.getUserId()).isEqualTo(ana.getId());
        assertThat(token.getCreatedBy()).isEqualTo(ana.getId());
        assertThat(token.getExpiresAt()).isEqualTo(clock.instant().plus(Duration.ofHours(24)));
    }

    @Test
    void insideATransactionTheEmailLeavesOnlyAfterCommit() {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            service.startVerification(ana, ES);
            assertThat(sender.sent).as("not before commit").isEmpty();
        });
        assertThat(sender.sent).hasSize(1);
    }

    @Test
    void aRolledBackSignUpSendsNothingAndKeepsNoLink() {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            service.startVerification(ana, ES);
            status.setRollbackOnly();
        });
        assertThat(sender.sent).isEmpty();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_token", Integer.class)).isZero();
    }

    @Test
    void aVerifiedOrUnsavedAccountIsAProgrammingError() {
        User verified = users.saveAndFlush(new User("bea@example.com", "h", UserRole.USER, clock.instant()));
        assertThatThrownBy(() -> service.startVerification(verified, ES)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> service.startVerification(
                User.unverified("cy@example.com", "h", UserRole.USER, clock.instant()), ES))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void withoutAMailServerNothingIsCreatedAndTheAccountStaysUnverified() {
        sender.enabled = false;

        service.startVerification(ana, ES);

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_token", Integer.class)).isZero();
        assertThat(service.resend(ana.getId(), ES)).isEqualTo(ResendOutcome.UNAVAILABLE);
        assertThat(verified()).isFalse();
    }

    @Test
    void theLinkVerifiesOnceAndThenReportsAlreadyVerified() {
        service.startVerification(ana, ES);
        String raw = sentToken(0);

        assertThat(service.verify(raw)).isEqualTo(Outcome.VERIFIED);
        assertThat(verified()).isTrue();
        assertThat(users.findById(ana.getId()).orElseThrow().getEmailVerifiedAt()).isEqualTo(clock.instant());
        assertThat(service.verify(raw)).isEqualTo(Outcome.ALREADY_VERIFIED);
        assertThat(service.isUnverified(ana.getId())).isFalse();
    }

    @Test
    void anExpiredLinkSaysSoAndVerifiesNothing() {
        service.startVerification(ana, ES);
        clock.advance(Duration.ofHours(24));

        assertThat(service.verify(sentToken(0))).isEqualTo(Outcome.EXPIRED);
        assertThat(verified()).isFalse();
    }

    @Test
    void unknownBlankAndForeignTokensAreInvalid() {
        TokenCodec codec = new TokenCodec();
        String reset = new AccountTokenService(tokenRepository, codec, clock, Duration.ofHours(1), Duration.ofHours(1))
                .issuePasswordReset(ana.getId(), ana.getId()).rawToken();

        assertThat(service.verify(null)).isEqualTo(Outcome.INVALID);
        assertThat(service.verify("")).isEqualTo(Outcome.INVALID);
        assertThat(service.verify(codec.newToken())).isEqualTo(Outcome.INVALID);
        assertThat(service.verify(reset)).as("a reset link is not a verification link").isEqualTo(Outcome.INVALID);
        assertThat(verified()).isFalse();
    }

    @Test
    void startingAgainRevokesTheEarlierLinkButResendKeepsIt() {
        service.startVerification(ana, ES);
        clock.advance(Duration.ofMinutes(2));
        service.startVerification(ana, ES);
        clock.advance(Duration.ofMinutes(2));
        assertThat(service.resend(ana.getId(), ES)).isEqualTo(ResendOutcome.SENT);

        assertThat(service.verify(sentToken(0))).as("revoked by the second start").isEqualTo(Outcome.INVALID);
        assertThat(service.verify(sentToken(1))).as("still valid after a resend").isEqualTo(Outcome.VERIFIED);
    }

    @Test
    void resendIsLimitedToThreeLinksAnHourAndOneAMinute() {
        service.startVerification(ana, ES);

        assertThat(service.resend(ana.getId(), ES)).as("cool-down").isEqualTo(ResendOutcome.RATE_LIMITED);
        clock.advance(Duration.ofSeconds(61));
        assertThat(service.resend(ana.getId(), ES)).isEqualTo(ResendOutcome.SENT);
        clock.advance(Duration.ofSeconds(61));
        assertThat(service.resend(ana.getId(), ES)).isEqualTo(ResendOutcome.SENT);
        clock.advance(Duration.ofMinutes(10));
        assertThat(service.resend(ana.getId(), ES)).as("three in the hour").isEqualTo(ResendOutcome.RATE_LIMITED);
        assertThat(sender.sent).hasSize(3);

        clock.advance(Duration.ofHours(1));
        assertThat(service.resend(ana.getId(), ES)).isEqualTo(ResendOutcome.SENT);
    }

    @Test
    void aVerifiedAccountIsNotSentAnything() {
        User bea = users.saveAndFlush(new User("bea@example.com", "h", UserRole.USER, clock.instant()));

        assertThat(service.resend(bea.getId(), ES)).isEqualTo(ResendOutcome.ALREADY_VERIFIED);
        assertThat(sender.sent).isEmpty();
    }

    @Test
    void theEmailNamesTheExpiryAndNeverCarriesTheRawTokenOutsideTheLink() {
        service.startVerification(ana, ES);

        OutboundEmail email = sender.sent.get(0);
        assertThat(email.subject()).isEqualTo("Confirmá tu email de Mis Finanzas");
        assertThat(email.text()).contains("vence en 24 horas");
        assertThat(email.html()).contains(BASE_URL + "/verify-email?token=" + sentToken(0));
    }
}
