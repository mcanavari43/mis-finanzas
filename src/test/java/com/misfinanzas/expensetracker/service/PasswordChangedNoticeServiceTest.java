package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.domain.User;
import com.misfinanzas.expensetracker.domain.UserRole;
import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.support.EmailTemplates;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.MessageSource;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The "your password changed" email: addressed to the account, async, no-op without a mail server, no token. */
@ExtendWith(OutputCaptureExtension.class)
class PasswordChangedNoticeServiceTest {

    private static final String BASE_URL = "https://finanzas.example.org";
    private static final Locale ES = Locale.forLanguageTag("es");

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

    private final UserRepository users = mock(UserRepository.class);
    private final RecordingSender sender = new RecordingSender();
    private final List<Runnable> queued = new ArrayList<>();
    private final MessageSource messages = EmailTemplates.bundles();
    private final Clock clock = Clock.fixed(Instant.parse("2026-10-27T17:42:00Z"), ZoneOffset.UTC);
    private final PublicBaseUrl baseUrl = PublicBaseUrl.of(BASE_URL, true);
    private final PasswordChangedNoticeService service = new PasswordChangedNoticeService(users, sender, messages,
            new EmailComposer(messages, EmailTemplates.engine(), baseUrl), baseUrl, clock, "Europe/Rome",
            queued::add);

    private void accountExists() {
        when(users.findById(7L)).thenReturn(Optional.of(new User("ana@example.com", "$2a$10$hash", UserRole.USER,
                Instant.now())));
    }

    private OutboundEmail runAndTakeTheEmail(Locale language) {
        service.notifyChanged(7L, language);
        assertThat(queued).hasSize(1);
        queued.forEach(Runnable::run);
        assertThat(sender.sent).hasSize(1);
        return sender.sent.get(0);
    }

    @Test
    void theAccountIsToldInSpanishWithVoseoWhenItsPasswordChanged() {
        accountExists();

        OutboundEmail email = runAndTakeTheEmail(ES);

        assertThat(email.to()).isEqualTo("ana@example.com");
        assertThat(email.subject()).isEqualTo("Se cambió tu contraseña de Mis Finanzas");
        assertThat(email.text()).contains("se cambió el").contains("Si no fuiste vos").contains("restablecé")
                .contains("enlace");
    }

    @Test
    void itSaysWhenInTheConfiguredZoneWithItsName() {
        accountExists();

        String text = runAndTakeTheEmail(ES).text();

        assertThat(text).contains("27 oct 2026 18:42 CET");
    }

    @Test
    void itLinksToForgotPasswordAndNeverCarriesAToken() {
        accountExists();

        OutboundEmail email = runAndTakeTheEmail(ES);

        assertThat(email.text()).contains(BASE_URL + "/forgot-password").doesNotContain("token");
        assertThat(email.html()).contains("href=\"" + BASE_URL + "/forgot-password\"").doesNotContain("token")
                .doesNotContain("/reset");
    }

    @Test
    void itIsInItalianForAnItalianRecipient() {
        accountExists();

        OutboundEmail email = runAndTakeTheEmail(Locale.ITALIAN);

        assertThat(email.subject()).isEqualTo("La password di Mis Finanzas è stata modificata");
        assertThat(email.text()).contains("Se non sei stato tu").contains("link").doesNotContain("enlace");
        assertThat(email.html()).contains("<html lang=\"it\"");
    }

    @Test
    void anyOtherLanguageGetsSpanish() {
        accountExists();

        assertThat(runAndTakeTheEmail(Locale.ENGLISH).subject()).isEqualTo("Se cambió tu contraseña de Mis Finanzas");
    }

    @Test
    void withoutAMailServerNothingIsEvenQueued() {
        sender.enabled = false;

        service.notifyChanged(7L, ES);

        assertThat(queued).isEmpty();
        assertThat(sender.sent).isEmpty();
    }

    @Test
    void theCallerNeverWaitsForTheMailServer() {
        accountExists();

        service.notifyChanged(7L, ES);

        assertThat(sender.sent).as("nothing is sent until the executor runs the task").isEmpty();
    }

    @Test
    void anUnknownAccountIsDroppedQuietly() {
        when(users.findById(7L)).thenReturn(Optional.empty());

        service.notifyChanged(7L, ES);
        queued.forEach(Runnable::run);

        assertThat(sender.sent).isEmpty();
    }

    @Test
    void aProviderFailureNeverEscapesAndTheLogHasNeitherTheAddressNorTheText(CapturedOutput output) {
        accountExists();
        sender.failing = true;

        service.notifyChanged(7L, ES);
        queued.forEach(Runnable::run);

        String own = output.getAll().lines().filter(line -> line.contains("PasswordChangedNoticeService"))
                .reduce("", (a, b) -> a + b);
        assertThat(own).contains("could not be sent").contains("EmailDeliveryException")
                .doesNotContain("ana@example.com").doesNotContain("forgot-password");
    }
}
