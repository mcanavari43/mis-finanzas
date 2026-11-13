package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.domain.TokenPurpose;
import com.misfinanzas.expensetracker.domain.User;
import com.misfinanzas.expensetracker.domain.UserRole;
import com.misfinanzas.expensetracker.repository.AccountTokenRepository;
import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.security.TokenCodec;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.MessageSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.thymeleaf.TemplateEngine;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executor;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * "Forgot password" against the real schema: what is created, emailed and audited for a known account, nothing at all
 * for anyone else, and the work runs on the executor so the caller cannot tell the two apart by waiting.
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:PasswordResetRequestServiceTest;MODE=PostgreSQL;"
        + "DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1")
@ExtendWith(OutputCaptureExtension.class)
class PasswordResetRequestServiceTest {

    private static final String BASE_URL = "https://finanzas.example.org";
    private static final Pattern LINK = Pattern.compile(Pattern.quote(BASE_URL) + "/reset\\?token=([\\w-]+)");

    /** Records what would have been sent; can be told to fail like a provider outage. */
    private static final class RecordingSender implements EmailSender {
        final List<OutboundEmail> sent = new ArrayList<>();
        boolean enabled = true;
        boolean failing;

        @Override
        public boolean enabled() {
            return enabled;
        }

        @Override
        public void send(OutboundEmail email) {
            if (failing) {
                throw new EmailDeliveryException();
            }
            sent.add(email);
        }
    }

    @Autowired
    private UserRepository users;

    @Autowired
    private AccountTokenRepository tokens;

    @Autowired
    private AccountTokenService tokenService;

    @Autowired
    private AccountAuditRecorder audit;

    @Autowired
    private MessageSource messages;

    @Autowired
    private TemplateEngine templateEngine;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private Clock clock;

    @Autowired
    private JdbcTemplate jdbc;

    private final RecordingSender sender = new RecordingSender();
    private final List<Runnable> queued = new ArrayList<>();
    private PasswordResetRequestService service;
    private long ana;

    @BeforeEach
    void setUp() {
        cleanUp();
        service = serviceWith(Runnable::run);
        ana = users.saveAndFlush(new User("ana@example.com", "$2a$10$hash", UserRole.USER, Instant.now())).getId();
    }

    @AfterEach
    void cleanUp() {
        jdbc.update("DELETE FROM account_audit");
        jdbc.update("DELETE FROM account_token");
        jdbc.update("DELETE FROM users");
    }

    private PasswordResetRequestService serviceWith(Executor executor) {
        PublicBaseUrl baseUrl = PublicBaseUrl.of(BASE_URL, true);
        return new PasswordResetRequestService(users, tokenService, audit, sender, messages,
                new EmailComposer(messages, templateEngine, baseUrl), baseUrl, transactionManager, clock, executor);
    }

    private String sentToken() {
        Matcher link = LINK.matcher(sender.sent.get(0).text());
        assertThat(link.find()).as("the email carries a reset link").isTrue();
        return link.group(1);
    }

    /** Only this class's own log lines: other tests in the run may turn on SQL bind logging, which is not ours. */
    private static String ownLog(CapturedOutput output) {
        return output.getAll().lines().filter(line -> line.contains("PasswordResetRequestService"))
                .collect(java.util.stream.Collectors.joining(" | "));
    }

    private List<String> auditRows() {
        return jdbc.queryForList("SELECT action || '|' || COALESCE(CAST(actor_user_id AS VARCHAR), '-') || '|'"
                + " || COALESCE(CAST(target_user_id AS VARCHAR), '-') || '|' || COALESCE(detail, '-')"
                + " FROM account_audit ORDER BY id", String.class);
    }

    @Test
    void aKnownAccountGetsAResetLinkByEmail() {
        service.request("ana@example.com", Locale.forLanguageTag("es"));

        assertThat(sender.sent).hasSize(1);
        assertThat(sender.sent.get(0).to()).isEqualTo("ana@example.com");
        String raw = sentToken();
        assertThat(tokenService.redeemableTarget(raw, TokenPurpose.PASSWORD_RESET)).hasValue(ana);
    }

    @Test
    void theLinkIsTheSingleUseResetLinkTheAdminPanelAlsoIssues() {
        service.request("ana@example.com", Locale.forLanguageTag("es"));

        var token = tokens.findByTokenHash(TokenCodec.hash(sentToken())).orElseThrow();
        assertThat(token.getPurpose()).isEqualTo(TokenPurpose.PASSWORD_RESET);
        assertThat(token.getUserId()).isEqualTo(ana);
        assertThat(token.getCreatedBy()).as("self-service: the account itself").isEqualTo(ana);
        assertThat(token.getExpiresAt()).isAfter(Instant.now().plusSeconds(23 * 3600));
    }

    @Test
    void theAddressIsMatchedIgnoringCaseAndSurroundingSpaces() {
        service.request("  Ana@Example.COM ", Locale.forLanguageTag("es"));

        assertThat(sender.sent).hasSize(1);
    }

    @Test
    void anUnknownAddressSendsAndCreatesAndAuditsNothing() {
        service.request("nobody@example.com", Locale.forLanguageTag("es"));

        assertThat(sender.sent).isEmpty();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_token", Integer.class)).isZero();
        assertThat(auditRows()).isEmpty();
    }

    @Test
    void aDisabledAccountGetsNothing() {
        users.updateEnabled(ana, false);

        service.request("ana@example.com", Locale.forLanguageTag("es"));

        assertThat(sender.sent).isEmpty();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_token", Integer.class)).isZero();
    }

    @Test
    void anUnverifiedAddressGetsNothing() {
        users.saveAndFlush(User.unverified("bea@example.com", "$2a$10$hash", UserRole.USER, Instant.now()));

        service.request("bea@example.com", Locale.forLanguageTag("es"));

        assertThat(sender.sent).isEmpty();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_token", Integer.class)).isZero();
        assertThat(auditRows()).isEmpty();
    }

    @Test
    void blankAndOversizedInputIsDroppedBeforeAnyWork() {
        service.request(null, Locale.forLanguageTag("es"));
        service.request("   ", Locale.forLanguageTag("es"));
        service.request("a".repeat(300) + "@example.com", Locale.forLanguageTag("es"));

        assertThat(sender.sent).isEmpty();
        assertThat(auditRows()).isEmpty();
    }

    @Test
    void withoutAMailServerNoLinkIsCreatedSoNobodyIsLockedOutOfAnExistingOne() {
        sender.enabled = false;
        String adminLink = tokenService.issuePasswordReset(ana, ana).rawToken();

        service.request("ana@example.com", Locale.forLanguageTag("es"));

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_token", Integer.class)).isEqualTo(1);
        assertThat(tokenService.isRedeemable(adminLink, TokenPurpose.PASSWORD_RESET)).isTrue();
        assertThat(auditRows()).isEmpty();
    }

    @Test
    void anEarlierLinkStaysValidSoAVisitorCannotCancelTheOneInTheInbox() {
        String earlier = tokenService.issuePasswordReset(ana, ana).rawToken();

        service.request("ana@example.com", Locale.forLanguageTag("es"));

        assertThat(tokenService.isRedeemable(earlier, TokenPurpose.PASSWORD_RESET)).isTrue();
        assertThat(tokenService.isRedeemable(sentToken(), TokenPurpose.PASSWORD_RESET)).isTrue();
    }

    @Test
    void theRequestAndTheSendAreAuditedAsReferencesToTheAccountOnly() {
        service.request("ana@example.com", Locale.forLanguageTag("es"));

        assertThat(auditRows()).containsExactly("RESET_REQUESTED|-|" + ana + "|-", "RESET_EMAIL_SENT|-|" + ana + "|-");
    }

    @Test
    void aProviderFailureLeavesTheRequestAuditedButNotTheSendAndNothingEscapes(CapturedOutput output) {
        sender.failing = true;

        service.request("ana@example.com", Locale.forLanguageTag("es"));

        assertThat(auditRows()).containsExactly("RESET_REQUESTED|-|" + ana + "|-");
        assertThat(ownLog(output)).contains("could not be sent").doesNotContain("ana@example.com");
    }

    @Test
    void neverLogsTheAddressOrTheLink(CapturedOutput output) {
        service.request("ana@example.com", Locale.forLanguageTag("es"));

        assertThat(ownLog(output)).doesNotContain("ana@example.com").doesNotContain(sentToken())
                .doesNotContain("/reset?token=");
    }

    @Test
    void theWorkRunsOnTheExecutorAndTheCallerDoesTheSameThingForAnyAddress() {
        PasswordResetRequestService async = serviceWith(queued::add);

        async.request("ana@example.com", Locale.forLanguageTag("es"));
        async.request("nobody@example.com", Locale.forLanguageTag("es"));

        assertThat(queued).as("one task per request, known or not").hasSize(2);
        assertThat(sender.sent).isEmpty();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_token", Integer.class)).isZero();

        queued.forEach(Runnable::run);

        assertThat(sender.sent).hasSize(1);
    }

    @Test
    void theEmailIsInSpanishWithVoseoAndTheWordEnlace() {
        service.request("ana@example.com", Locale.forLanguageTag("es"));

        OutboundEmail email = sender.sent.get(0);
        assertThat(email.subject()).isEqualTo("Restablecé tu contraseña de Mis Finanzas");
        assertThat(email.text()).contains("enlace").contains("Si no lo pediste").contains("24 horas")
                .contains(BASE_URL + "/reset?token=");
    }

    @Test
    void theEmailIsInItalianForAnItalianVisitor() {
        service.request("ana@example.com", Locale.forLanguageTag("it"));

        OutboundEmail email = sender.sent.get(0);
        assertThat(email.subject()).isEqualTo("Reimposta la password di Mis Finanzas");
        assertThat(email.text()).contains("link").contains("24 ore").doesNotContain("enlace");
    }

    @Test
    void anyOtherLanguageGetsSpanish() {
        service.request("ana@example.com", Locale.ENGLISH);

        assertThat(sender.sent.get(0).subject()).isEqualTo("Restablecé tu contraseña de Mis Finanzas");
    }

    @Test
    void theTextPartIsTheSameMessageAsBeforeTheHtmlLayout() {
        service.request("ana@example.com", Locale.forLanguageTag("es"));

        assertThat(sender.sent.get(0).text()).isEqualTo("Hola:\n\nPediste restablecer la contraseña de tu cuenta de "
                + "Mis Finanzas. Abrí este enlace para elegir una nueva:\n\n" + BASE_URL + "/reset?token=" + sentToken()
                + "\n\nEl enlace se puede usar una sola vez y vence en 24 horas.\n\nSi no lo pediste, ignorá este "
                + "correo: tu contraseña no cambia.\n");
    }

    @Test
    void theItalianTextPartIsTheSameMessageAsBeforeTheHtmlLayout() {
        service.request("ana@example.com", Locale.forLanguageTag("it"));

        assertThat(sender.sent.get(0).text()).isEqualTo("Ciao,\n\nhai chiesto di reimpostare la password del tuo "
                + "account Mis Finanzas. Apri questo link per sceglierne una nuova:\n\n" + BASE_URL + "/reset?token="
                + sentToken() + "\n\nIl link si può usare una sola volta e scade tra 24 ore.\n\nSe non l'hai chiesto "
                + "tu, ignora questa email: la tua password non cambia.\n");
    }

    @Test
    void theHtmlPartCarriesTheButtonTheLogoAndTheFooterHost() {
        service.request("ana@example.com", Locale.forLanguageTag("es"));

        assertThat(sender.sent.get(0).html())
                .contains("href=\"" + BASE_URL + "/reset?token=" + sentToken() + "\"")
                .contains("Elegir una contraseña nueva")
                .contains("src=\"" + BASE_URL + "/icons/icon-192.png\"")
                .contains("finanzas.example.org")
                .contains("<html lang=\"es\"");
    }

    @Test
    void theItalianHtmlPartIsInItalianToo() {
        service.request("ana@example.com", Locale.forLanguageTag("it"));

        assertThat(sender.sent.get(0).html()).contains("<html lang=\"it\"").contains("Scegli una nuova password")
                .contains("Logo di Mis Finanzas").contains("non l&#39;hai chiesto tu");
    }
}
