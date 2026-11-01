package com.misfinanzas.expensetracker.service;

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

import static org.assertj.core.api.Assertions.assertThat;

/** The invitation email an admin sends from the link card: the same link, in the shared layout, with honest feedback. */
@ExtendWith(OutputCaptureExtension.class)
class InvitationEmailServiceTest {

    private static final String BASE_URL = "https://finanzas.example.org";
    private static final String LINK = BASE_URL + "/register?token=abc_-123";
    private static final Instant NOW = Instant.parse("2026-10-27T17:42:00Z");
    private static final Instant EXPIRES = NOW.plusSeconds(48 * 3600);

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

    private final RecordingSender sender = new RecordingSender();
    private final MessageSource messages = EmailTemplates.bundles();
    private final InvitationEmailService service = new InvitationEmailService(sender, messages,
            new EmailComposer(messages, EmailTemplates.engine(), PublicBaseUrl.of(BASE_URL, true)),
            Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void itIsEnabledWhenTheMailServerIs() {
        assertThat(service.enabled()).isTrue();
        sender.enabled = false;
        assertThat(service.enabled()).isFalse();
    }

    @Test
    void itEmailsTheGivenLinkToTheGivenAddressInSpanish() {
        boolean sent = service.send("ana@example.com", LINK, EXPIRES, Locale.forLanguageTag("es"));

        assertThat(sent).isTrue();
        OutboundEmail email = sender.sent.get(0);
        assertThat(email.to()).isEqualTo("ana@example.com");
        assertThat(email.subject()).isEqualTo("Tu invitación a Mis Finanzas");
        assertThat(email.text()).contains(LINK).contains("enlace").contains("48 horas")
                .contains("Si no esperabas esta invitación");
        assertThat(email.html()).contains("href=\"" + LINK + "\"").contains("Crear mi cuenta")
                .contains("src=\"" + BASE_URL + "/icons/icon-192.png\"");
    }

    @Test
    void itWritesItalianWhenAsked() {
        service.send("ana@example.com", LINK, EXPIRES, Locale.ITALIAN);

        OutboundEmail email = sender.sent.get(0);
        assertThat(email.subject()).isEqualTo("Il tuo invito a Mis Finanzas");
        assertThat(email.text()).contains(LINK).contains("48 ore").doesNotContain("enlace");
        assertThat(email.html()).contains("<html lang=\"it\"").contains("Crea il mio account");
    }

    @Test
    void anotherLanguageGetsSpanish() {
        service.send("ana@example.com", LINK, EXPIRES, Locale.ENGLISH);

        assertThat(sender.sent.get(0).subject()).isEqualTo("Tu invitación a Mis Finanzas");
    }

    @Test
    void withoutAMailServerNothingIsSentAndTheAnswerIsNo() {
        sender.enabled = false;

        assertThat(service.send("ana@example.com", LINK, EXPIRES, Locale.ITALIAN)).isFalse();
        assertThat(sender.sent).isEmpty();
    }

    @Test
    void aProviderFailureIsAnswerNoAndTheLogHasNeitherTheAddressNorTheLink(CapturedOutput output) {
        sender.failing = true;

        assertThat(service.send("ana@example.com", LINK, EXPIRES, Locale.ITALIAN)).isFalse();

        String own = output.getAll().lines().filter(line -> line.contains("InvitationEmailService"))
                .reduce("", (a, b) -> a + b);
        assertThat(own).contains("could not be sent").contains("EmailDeliveryException")
                .doesNotContain("ana@example.com").doesNotContain("token");
    }
}
