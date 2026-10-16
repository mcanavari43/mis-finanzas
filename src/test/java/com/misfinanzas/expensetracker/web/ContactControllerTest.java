package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.domain.ContactChannel;
import com.misfinanzas.expensetracker.domain.ContactMethod;
import com.misfinanzas.expensetracker.service.ContactRequestService;
import com.misfinanzas.expensetracker.service.ContactRequestService.Submission;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.context.MessageSourceAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.context.annotation.Bean;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

/**
 * The "Quiero usarla" page in isolation (security filters off; the real chain, CSRF and the permitAll rule
 * are exercised in {@code ContactPageIntegrationTest}). The clock is controlled by the test, so the minimum
 * fill time and the hourly limit are checked without waiting.
 */
@WebMvcTest({ContactController.class, ContactSentController.class})
@AutoConfigureMockMvc(addFilters = false)
@ImportAutoConfiguration(MessageSourceAutoConfiguration.class)
class ContactControllerTest {

    private static final String ADDRESS = "203.0.113.7";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private MutableClock clock;

    @MockitoBean
    private ContactRequestService requests;

    @TestConfiguration
    static class TestClock {
        @Bean
        MutableClock clock() {
            return new MutableClock(Instant.parse("2026-10-14T10:00:00Z"));
        }
    }

    /** A clock the test moves forward by hand. */
    static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant start) {
            this.now = start;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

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
    }

    private MockHttpSession session;

    @BeforeEach
    void openTheForm() throws Exception {
        clock.advance(Duration.ofDays(1)); // a fresh hour for the per-address limit in every test
        session = new MockHttpSession();
        mockMvc.perform(get("/contacto").session(session)).andExpect(status().isOk());
    }

    private static RequestPostProcessor from(String address) {
        return request -> {
            request.setRemoteAddr(address);
            return request;
        };
    }

    /** A complete, valid submission; any field set with {@code .param(...)} on the result replaces the default. */
    private MockHttpServletRequestBuilder validPost() {
        Map<String, String> defaults = new LinkedHashMap<>();
        defaults.put("name", "  Ana  ");
        defaults.put("contactChannel", "EMAIL");
        defaults.put("contactWhatsapp", "");
        defaults.put("contactEmail", " ana@example.com ");
        defaults.put("currentMethods", "SPREADSHEET");
        defaults.put("otherApp", "");
        defaults.put("otherAppsFeedback", "");
        defaults.put("wish", "  Que me avise cuando me paso del presupuesto.  ");
        defaults.put("website", "");
        return post("/contacto").session(session).with(from(ADDRESS)).with(request -> {
            defaults.forEach((field, value) -> {
                if (request.getParameter(field) == null) {
                    request.setParameter(field, value);
                }
            });
            return request;
        });
    }

    private Submission submitted() {
        ArgumentCaptor<Submission> captor = ArgumentCaptor.forClass(Submission.class);
        verify(requests).submit(captor.capture(), any(Locale.class));
        return captor.getValue();
    }

    // ---- the page ---------------------------------------------------------------------------

    @Test
    void theFormAsksTheFiveQuestionsAndHasAHiddenHoneypot() throws Exception {
        String html = mockMvc.perform(get("/contacto")).andExpect(status().isOk())
                .andExpect(view().name("contact")).andReturn().getResponse().getContentAsString();

        assertThat(html)
                .contains("¡Gracias por el interés!")
                .contains("¿Cómo te llamás?")
                .contains("¿Por dónde querés que te escriba?")
                .contains("Te voy a escribir solo por el medio que elijas.")
                .contains("Tu número de WhatsApp").contains("placeholder=\"+39 333 123 4567\"")
                .contains("Tu email").contains("placeholder=\"ana@mail.com\"")
                .doesNotContain("¿Cómo te contacto?")
                .contains("Hoy, ¿cómo llevás tus gastos?")
                .contains("No los llevo").contains("Excel o planilla").contains("La app de mi banco o Mercado Pago")
                .contains("Otra app").contains("Papel o notas")
                .contains("¿Cuál?")
                .contains("Si probaste otras apps, la de tu banco o Mercado Pago: ¿qué no te convenció?")
                .contains("¿Qué te gustaría que esta app haga por vos?")
                .contains("href=\"/privacidad\"")
                .containsPattern("<div class=\"contact-hp\" aria-hidden=\"true\">")
                .containsPattern("<input id=\"website\" type=\"text\" name=\"website\" tabindex=\"-1\"");
        assertThat(html).containsPattern("name=\"name\"[^>]*maxlength=\"100\"")
                .containsPattern("name=\"contactEmail\"[^>]*maxlength=\"200\"")
                .containsPattern("name=\"otherApp\"[^>]*maxlength=\"100\"")
                .containsPattern("name=\"wish\"[^>]*maxlength=\"2000\"");
    }

    @Test
    void theFormIsInItalianWithSatispayForAnItalianVisitor() throws Exception {
        String html = mockMvc.perform(get("/contacto").locale(Locale.ITALIAN).header("Accept-Language", "it"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        assertThat(html).contains("Grazie per l&#39;interesse!").contains("L&#39;app della mia banca o Satispay")
                .doesNotContain("Mercado Pago");
    }

    @Test
    void openingTheFormRemembersWhenItWasRendered() {
        assertThat(session.getAttribute(ContactController.RENDERED_AT)).isEqualTo(clock.instant());
    }

    @Test
    void theThankYouPageReplacesTheForm() throws Exception {
        String html = mockMvc.perform(get("/contacto").param("sent", "")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(html).contains("¡Gracias! Te escribo pronto, de persona a persona.").doesNotContain("<form");
    }

    // ---- a real visitor ---------------------------------------------------------------------

    @Test
    void aNormalSubmissionIsStoredTrimmedAndRedirectsToTheThankYou() throws Exception {
        clock.advance(Duration.ofSeconds(20));

        mockMvc.perform(validPost()).andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/contacto?sent"));

        Submission stored = submitted();
        assertThat(stored.name()).isEqualTo("Ana");
        assertThat(stored.contact()).isEqualTo("ana@example.com");
        assertThat(stored.contactChannel()).isEqualTo(ContactChannel.EMAIL);
        assertThat(stored.currentMethods()).containsExactly(ContactMethod.SPREADSHEET);
        assertThat(stored.wish()).isEqualTo("Que me avise cuando me paso del presupuesto.");
    }

    @Test
    void exactlyTheMinimumFillTimeIsEnough() throws Exception {
        clock.advance(Duration.ofSeconds(3));

        mockMvc.perform(validPost()).andExpect(redirectedUrl("/contacto?sent"));

        verify(requests).submit(any(), any());
    }

    @Test
    void windowsLineBreaksCountAsOneCharacterLikeInTheBrowser() throws Exception {
        clock.advance(Duration.ofSeconds(20));
        String wish = "a\r\n".repeat(999) + "a"; // 2998 characters as sent, 1999 once CRLF becomes LF

        mockMvc.perform(validPost().param("wish", wish)).andExpect(redirectedUrl("/contacto?sent"));

        assertThat(submitted().wish()).hasSize(1999).doesNotContain("\r");
    }

    @Test
    void theOtherAppAnswerAndTheFeedbackAreKept() throws Exception {
        clock.advance(Duration.ofSeconds(20));

        mockMvc.perform(validPost().param("currentMethods", "OTHER_APP").param("otherApp", " Fintonic ")
                .param("otherAppsFeedback", " Demasiados anuncios. ")).andExpect(redirectedUrl("/contacto?sent"));

        Submission stored = submitted();
        assertThat(stored.otherApp()).isEqualTo("Fintonic");
        assertThat(stored.otherAppsFeedback()).isEqualTo("Demasiados anuncios.");
    }

    // ---- validation -------------------------------------------------------------------------

    @Test
    void missingRequiredAnswersShowTheFormAgainAndStoreNothing() throws Exception {
        clock.advance(Duration.ofSeconds(20));

        String html = mockMvc.perform(validPost().param("name", "   ").param("contactChannel", "")
                        .param("currentMethods", "").param("wish", " "))
                .andExpect(status().isOk()).andExpect(view().name("contact"))
                .andExpect(model().attributeHasFieldErrors("form", "name", "contactChannel", "currentMethods",
                        "wish"))
                .andReturn().getResponse().getContentAsString();

        assertThat(html).contains("Completá este campo.").contains("Elegí una opción.")
                .contains("Elegí por dónde querés que te escriba.");
        verify(requests, never()).submit(any(), any());
    }

    @Test
    void severalMethodsAreStoredAsASet() throws Exception {
        clock.advance(Duration.ofSeconds(20));

        mockMvc.perform(validPost().param("currentMethods", "PAPER", "OTHER_APP", "SPREADSHEET")
                .param("otherApp", "Fintonic")).andExpect(redirectedUrl("/contacto?sent"));

        assertThat(submitted().currentMethods()).containsExactly(ContactMethod.SPREADSHEET, ContactMethod.OTHER_APP,
                ContactMethod.PAPER);
    }

    @Test
    void noneCombinedWithAnotherMethodIsRejectedKeepingEveryAnswer() throws Exception {
        clock.advance(Duration.ofSeconds(20));

        String html = mockMvc.perform(validPost().param("currentMethods", "NONE", "PAPER"))
                .andExpect(status().isOk())
                .andExpect(model().attributeHasFieldErrorCode("form", "currentMethods", "contact.error.noneExclusive"))
                .andReturn().getResponse().getContentAsString();

        assertThat(html).contains("«No los llevo» no se puede combinar con otras opciones.")
                .contains("value=\"Ana\"")
                .containsPattern("value=\"NONE\"[^>]*checked").containsPattern("value=\"PAPER\"[^>]*checked")
                .doesNotContainPattern("value=\"SPREADSHEET\"[^>]*checked");
        verify(requests, never()).submit(any(), any());
    }

    @Test
    void theMethodsAreCheckboxesAndWhichOneIsRevealedByCssOnlyWhenOtherAppIsTicked() throws Exception {
        String html = mockMvc.perform(get("/contacto")).andReturn().getResponse().getContentAsString();

        assertThat(html).containsPattern("type=\"checkbox\"[^>]*name=\"currentMethods\"[^>]*value=\"NONE\"")
                .doesNotContainPattern("type=\"radio\"[^>]*name=\"currentMethods\"")
                // the checkbox comes before the panel, as its sibling, so "#methodOTHER_APP:checked ~ panel" works
                .containsPattern("(?s)id=\"methodOTHER_APP\".*class=\"field contact-other-app\"")
                .doesNotContainPattern("<script(?![^>]*\\ssrc=)[^>]*>").doesNotContain(" style=\"");
    }

    @Test
    void theWhichAppInputKeepsItsValueAndStaysRevealedWhenOtherAppWasTicked() throws Exception {
        clock.advance(Duration.ofSeconds(20));

        String html = mockMvc.perform(validPost().param("currentMethods", "OTHER_APP", "PAPER")
                        .param("otherApp", "Fintonic").param("wish", ""))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        assertThat(html).containsPattern("id=\"methodOTHER_APP\"[^>]*checked").contains("value=\"Fintonic\"");
    }

    @Test
    void theWhichAppAnswerIsDroppedFromTheSubmissionWhenOtherAppIsNotTicked() throws Exception {
        clock.advance(Duration.ofSeconds(20));

        mockMvc.perform(validPost().param("currentMethods", "PAPER").param("otherApp", "o".repeat(500)))
                .andExpect(redirectedUrl("/contacto?sent"));

        assertThat(submitted().currentMethods()).containsExactly(ContactMethod.PAPER);
    }

    @Test
    void anUnknownOptionIsRejectedLikeAMissingOne() throws Exception {
        clock.advance(Duration.ofSeconds(20));

        mockMvc.perform(validPost().param("currentMethods", "CRYPTO"))
                .andExpect(status().isOk())
                .andExpect(model().attributeHasFieldErrorCode("form", "currentMethods", "contact.error.chooseOne"));
        verify(requests, never()).submit(any(), any());
    }

    @Test
    void overlongAnswersAreRejectedWithTheLimit() throws Exception {
        clock.advance(Duration.ofSeconds(20));

        String html = mockMvc.perform(validPost().param("name", "n".repeat(101))
                        .param("currentMethods", "OTHER_APP").param("otherApp", "o".repeat(101))
                        .param("otherAppsFeedback", "f".repeat(2001)).param("wish", "w".repeat(2001)))
                .andExpect(status().isOk())
                .andExpect(model().attributeHasFieldErrors("form", "name", "otherApp",
                        "otherAppsFeedback", "wish"))
                .andReturn().getResponse().getContentAsString();

        assertThat(html).contains("Es demasiado largo: máximo 100 caracteres.")
                .contains("Es demasiado largo: máximo 2000 caracteres.");
        verify(requests, never()).submit(any(), any());
    }

    @Test
    void theAnswersAreKeptWhenTheFormComesBackWithAnError() throws Exception {
        clock.advance(Duration.ofSeconds(20));

        String html = mockMvc.perform(validPost().param("wish", "").param("otherAppsFeedback", "<b>nada</b>"))
                .andReturn().getResponse().getContentAsString();

        assertThat(html).contains("value=\"Ana\"").contains("&lt;b&gt;nada&lt;/b&gt;")
                .containsPattern("value=\"SPREADSHEET\"[^>]*checked");
    }

    @Test
    void anOverlongWhichAppIsIgnoredUnlessOtherAppIsChosen() throws Exception {
        clock.advance(Duration.ofSeconds(20));

        mockMvc.perform(validPost().param("otherApp", "o".repeat(500))).andExpect(redirectedUrl("/contacto?sent"));
    }

    // ---- the contact channel ----------------------------------------------------------------

    @Test
    void aWhatsappNumberIsStoredNormalizedWithThePlusOfItsInternationalPrefix() throws Exception {
        clock.advance(Duration.ofSeconds(20));

        mockMvc.perform(validPost().param("contactChannel", "WHATSAPP").param("contactWhatsapp", "0039 333-123 4567")
                .param("contactEmail", "no-se-usa")).andExpect(redirectedUrl("/contacto?sent"));

        Submission stored = submitted();
        assertThat(stored.contactChannel()).isEqualTo(ContactChannel.WHATSAPP);
        assertThat(stored.contact()).isEqualTo("+393331234567");
    }

    @Test
    void aWhatsappNumberWithoutPrefixIsStoredAsItsDigits() throws Exception {
        clock.advance(Duration.ofSeconds(20));

        mockMvc.perform(validPost().param("contactChannel", "WHATSAPP").param("contactWhatsapp", "(333) 123.4567"))
                .andExpect(redirectedUrl("/contacto?sent"));

        assertThat(submitted().contact()).isEqualTo("3331234567");
    }

    @Test
    void onlyTheInputOfTheChosenChannelIsValidated() throws Exception {
        clock.advance(Duration.ofSeconds(20));

        mockMvc.perform(validPost().param("contactWhatsapp", "basura")).andExpect(redirectedUrl("/contacto?sent"));

        assertThat(submitted().contact()).isEqualTo("ana@example.com");
    }

    @Test
    void anInvalidNumberShowsTheErrorOnTheFieldKeepsTheAnswersAndStoresNothing() throws Exception {
        clock.advance(Duration.ofSeconds(20));

        String html = mockMvc.perform(validPost().param("contactChannel", "WHATSAPP")
                        .param("contactWhatsapp", "WhatsApp"))
                .andExpect(status().isOk()).andExpect(view().name("contact"))
                .andExpect(model().attributeHasFieldErrorCode("form", "contactWhatsapp", "contact.error.whatsapp"))
                .andReturn().getResponse().getContentAsString();

        assertThat(html).contains("Revisá el número: tiene que tener entre 8 y 15 dígitos.")
                .contains("value=\"Ana\"").contains("value=\"WhatsApp\"")
                .containsPattern("value=\"WHATSAPP\"[^>]*checked")
                .contains("contact-channel-whatsapp has-error");
        verify(requests, never()).submit(any(), any());
    }

    @Test
    void anInvalidEmailShowsTheErrorOnTheFieldAndStoresNothing() throws Exception {
        clock.advance(Duration.ofSeconds(20));

        String html = mockMvc.perform(validPost().param("contactEmail", "email"))
                .andExpect(status().isOk())
                .andExpect(model().attributeHasFieldErrorCode("form", "contactEmail", "contact.error.email"))
                .andReturn().getResponse().getContentAsString();

        assertThat(html).contains("Revisá el email: no parece válido.");
        verify(requests, never()).submit(any(), any());
    }

    @Test
    void anEmailMustBeTheWholeValueAndFitTheColumn() throws Exception {
        clock.advance(Duration.ofSeconds(20));

        mockMvc.perform(validPost().param("contactEmail", "mi mail es ana@example.com"))
                .andExpect(model().attributeHasFieldErrorCode("form", "contactEmail", "contact.error.email"));
        mockMvc.perform(validPost().param("contactEmail", "a".repeat(200) + "@example.com"))
                .andExpect(model().attributeHasFieldErrorCode("form", "contactEmail", "contact.error.email"));
        verify(requests, never()).submit(any(), any());
    }

    @Test
    void noOrUnknownChannelAsksToChooseOne() throws Exception {
        clock.advance(Duration.ofSeconds(20));

        mockMvc.perform(validPost().param("contactChannel", "SMS"))
                .andExpect(model().attributeHasFieldErrorCode("form", "contactChannel", "contact.error.channel"));
        verify(requests, never()).submit(any(), any());
    }

    @Test
    void invalidContactsDoNotUseUpTheRateLimit() throws Exception {
        clock.advance(Duration.ofSeconds(20));
        for (int i = 0; i < ContactController.SUBMIT_LIMIT + 2; i++) {
            mockMvc.perform(validPost().param("contactChannel", "WHATSAPP").param("contactWhatsapp", "1234"))
                    .andExpect(status().isOk());
        }

        mockMvc.perform(validPost()).andExpect(redirectedUrl("/contacto?sent"));
        verify(requests).submit(any(), any());
    }

    @Test
    void theChannelChoiceIsPlainMarkupWithoutScriptOrInlineStyle() throws Exception {
        String html = mockMvc.perform(get("/contacto")).andReturn().getResponse().getContentAsString();

        assertThat(html).containsPattern("type=\"radio\"[^>]*name=\"contactChannel\"[^>]*value=\"WHATSAPP\"")
                .containsPattern("type=\"radio\"[^>]*name=\"contactChannel\"[^>]*value=\"EMAIL\"")
                .containsPattern("id=\"contactWhatsapp\"[^>]*name=\"contactWhatsapp\"")
                .containsPattern("id=\"contactEmail\"[^>]*name=\"contactEmail\"")
                .doesNotContainPattern("<script(?![^>]*\\ssrc=)[^>]*>").doesNotContain(" style=\"");
    }

    @Test
    void theChannelQuestionIsInItalianForAnItalianVisitor() throws Exception {
        String html = mockMvc.perform(get("/contacto").locale(Locale.ITALIAN).header("Accept-Language", "it"))
                .andReturn().getResponse().getContentAsString();

        assertThat(html).contains("Dove preferisci che ti scriva?").contains("Il tuo numero WhatsApp")
                .contains("La tua email").contains("Ti scrivo solo attraverso il canale che scegli.");
    }

    // ---- bots and expired forms --------------------------------------------------------------

    /** Opens the form again in the same session and waits long enough, as a person would. */
    private void reopenTheForm() throws Exception {
        mockMvc.perform(get("/contacto").session(session)).andExpect(status().isOk());
        clock.advance(Duration.ofSeconds(20));
    }

    @Test
    void aFilledHoneypotIsThankedButNothingIsStoredAndTheRenderTimeIsUsedUp() throws Exception {
        clock.advance(Duration.ofSeconds(20));

        mockMvc.perform(validPost().param("website", "https://spam.example"))
                .andExpect(redirectedUrl("/contacto?sent"));

        verify(requests, never()).submit(any(), any());
        assertThat(session.getAttribute(ContactController.RENDERED_AT)).isNull();
    }

    @Test
    void aSubmissionFasterThanTheMinimumFillTimeIsThankedButNothingIsStored() throws Exception {
        clock.advance(Duration.ofMillis(2999));

        mockMvc.perform(validPost()).andExpect(redirectedUrl("/contacto?sent"));

        verify(requests, never()).submit(any(), any());
    }

    @Test
    void aSuccessfulSubmissionUsesUpTheRenderTimeSoTheNextOneNeedsTheFormAgain() throws Exception {
        clock.advance(Duration.ofSeconds(20));
        mockMvc.perform(validPost()).andExpect(redirectedUrl("/contacto?sent"));
        assertThat(session.getAttribute(ContactController.RENDERED_AT)).isNull();

        // Replaying the same POST is not stored again: the form comes back asking to send it once more.
        mockMvc.perform(validPost()).andExpect(status().isOk()).andExpect(model().attribute("expired", true));
        verify(requests, times(1)).submit(any(), any());
    }

    @Test
    void aPostWithoutARenderTimeKeepsTheAnswersAndAsksToSendAgain() throws Exception {
        MockHttpSession expired = new MockHttpSession(); // e.g. the session timed out while the person typed
        clock.advance(Duration.ofMinutes(45));

        String html = mockMvc.perform(validPost().session(expired).param("otherAppsFeedback", "Muchos anuncios."))
                .andExpect(status().isOk()).andExpect(view().name("contact"))
                .andReturn().getResponse().getContentAsString();

        assertThat(html).contains("Pasó mucho tiempo desde que abriste el formulario. Revisá tus respuestas y "
                        + "envialo de nuevo.")
                .contains("value=\"Ana\"").contains("Muchos anuncios.");
        verify(requests, never()).submit(any(), any());
        assertThat(expired.getAttribute(ContactController.RENDERED_AT)).isEqualTo(clock.instant());

        // Sending it again a few seconds later goes through.
        clock.advance(Duration.ofSeconds(5));
        mockMvc.perform(validPost().session(expired)).andExpect(redirectedUrl("/contacto?sent"));
        verify(requests).submit(any(), any());
    }

    @Test
    void aPostWithNoSessionAtAllIsNotThrownAwayEither() throws Exception {
        String html = mockMvc.perform(post("/contacto").with(from(ADDRESS)).param("name", "Ana")
                        .param("currentMethods", "NONE").param("wish", "y"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        assertThat(html).contains("Pasó mucho tiempo").contains("value=\"Ana\"");
        verify(requests, never()).submit(any(), any());
    }

    @Test
    void aTamperedRenderTimeIsTreatedAsMissing() throws Exception {
        clock.advance(Duration.ofSeconds(20));
        session.setAttribute(ContactController.RENDERED_AT, "2020-01-01T00:00:00Z");

        mockMvc.perform(validPost()).andExpect(status().isOk()).andExpect(model().attribute("expired", true));

        verify(requests, never()).submit(any(), any());
    }

    @Test
    void controlCharactersAreDroppedBeforeValidationAndStorage() throws Exception {
        clock.advance(Duration.ofSeconds(20));

        mockMvc.perform(validPost().param("name", "A\u0000n\u0007a\u001B").param("wish", "uno\r\ndos\tbis\u0000"))
                .andExpect(redirectedUrl("/contacto?sent"));

        assertThat(submitted().name()).isEqualTo("Ana");
        assertThat(submitted().wish()).isEqualTo("uno\ndos\tbis");
    }

    @Test
    void aNameMadeOnlyOfControlCharactersIsMissing() throws Exception {
        clock.advance(Duration.ofSeconds(20));

        mockMvc.perform(validPost().param("name", "\u0000\u0000"))
                .andExpect(status().isOk())
                .andExpect(model().attributeHasFieldErrorCode("form", "name", "contact.error.required"));
        verify(requests, never()).submit(any(), any());
    }

    // ---- per-address limit ----------------------------------------------------------------------

    @Test
    void theSixthRequestInAnHourFromOneAddressIsRefusedFriendlyAndNotStored() throws Exception {
        clock.advance(Duration.ofSeconds(20));
        for (int i = 0; i < ContactController.SUBMIT_LIMIT; i++) {
            mockMvc.perform(validPost()).andExpect(redirectedUrl("/contacto?sent"));
            reopenTheForm();
        }
        verify(requests, times(ContactController.SUBMIT_LIMIT)).submit(any(), any());
        clearInvocations(requests);

        String html = mockMvc.perform(validPost()).andExpect(status().isTooManyRequests())
                .andExpect(view().name("contact")).andReturn().getResponse().getContentAsString();

        assertThat(html).contains("Llegaron varios mensajes desde tu conexión en la última hora.")
                .contains("value=\"Ana\"");
        verify(requests, never()).submit(any(), any());

        // Another address is not affected, and the first one may write again an hour later.
        mockMvc.perform(validPost().with(from("198.51.100.9"))).andExpect(redirectedUrl("/contacto?sent"));
        reopenTheForm();
        clock.advance(ContactController.WINDOW);
        mockMvc.perform(validPost()).andExpect(redirectedUrl("/contacto?sent"));
        verify(requests, times(2)).submit(any(), any());
    }

    @Test
    void ipv6AddressesShareTheLimitOfTheirSlash64() throws Exception {
        clock.advance(Duration.ofSeconds(20));
        for (int i = 0; i < ContactController.SUBMIT_LIMIT; i++) {
            mockMvc.perform(validPost().with(from("2001:db8:1:2::" + Integer.toHexString(i + 1))))
                    .andExpect(redirectedUrl("/contacto?sent"));
            reopenTheForm();
        }

        mockMvc.perform(validPost().with(from("2001:db8:1:2:ffff:eeee:dddd:cccc")))
                .andExpect(status().isTooManyRequests());
        mockMvc.perform(validPost().with(from("2001:db8:1:3::1"))).andExpect(redirectedUrl("/contacto?sent"));
    }

    @Test
    void theLimiterKeyIsTheFullIpv4AddressOrTheIpv6Slash64() {
        assertThat(ContactController.clientKey("203.0.113.7")).isEqualTo("contact:203.0.113.7");
        assertThat(ContactController.clientKey("2001:db8:1:2:aaaa::1"))
                .isEqualTo(ContactController.clientKey("2001:0DB8:0001:0002:bbbb:cccc:dddd:2"))
                .isEqualTo(ContactController.clientKey("fe80::1%eth0".replace("fe80::1", "2001:db8:1:2::9")))
                .isEqualTo("contact:20010db800010002::/64");
        assertThat(ContactController.clientKey("2001:db8:1:3::1")).isNotEqualTo(ContactController.clientKey(
                "2001:db8:1:2::1"));
        assertThat(ContactController.clientKey("::1")).isEqualTo("contact:0000000000000000::/64");
        assertThat(ContactController.clientKey("not:an:address")).isEqualTo("contact:not:an:address");
        assertThat(ContactController.clientKey(null)).isEqualTo("contact:null");
    }

    @Test
    void invalidAndBotSubmissionsDoNotUseUpTheLimit() throws Exception {
        clock.advance(Duration.ofSeconds(20));
        for (int i = 0; i < 10; i++) {
            mockMvc.perform(validPost().param("wish", ""));
            mockMvc.perform(validPost().param("website", "x"));
            reopenTheForm();
        }

        mockMvc.perform(validPost()).andExpect(redirectedUrl("/contacto?sent"));
        verify(requests).submit(any(), any());
    }
}
