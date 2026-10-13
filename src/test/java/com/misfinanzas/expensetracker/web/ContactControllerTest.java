package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.domain.ContactMethod;
import com.misfinanzas.expensetracker.security.RateLimiter;
import com.misfinanzas.expensetracker.security.SlidingWindowRateLimiter;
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
import org.springframework.boot.test.mock.mockito.MockBean;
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
@WebMvcTest(ContactController.class)
@AutoConfigureMockMvc(addFilters = false)
@ImportAutoConfiguration(MessageSourceAutoConfiguration.class)
class ContactControllerTest {

    private static final String ADDRESS = "203.0.113.7";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private MutableClock clock;

    @MockBean
    private ContactRequestService requests;

    @TestConfiguration
    static class ClockAndLimiter {
        @Bean
        MutableClock clock() {
            return new MutableClock(Instant.parse("2026-10-14T10:00:00Z"));
        }

        @Bean
        RateLimiter rateLimiter(MutableClock clock) {
            return new SlidingWindowRateLimiter(clock, SlidingWindowRateLimiter.DEFAULT_MAX_KEYS);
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
        defaults.put("contact", " ana@example.com ");
        defaults.put("currentMethod", "SPREADSHEET");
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
                .contains("¿Cómo te contacto?")
                .contains("Email o WhatsApp, lo que prefieras.")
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
                .containsPattern("name=\"contact\"[^>]*maxlength=\"200\"")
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
        assertThat(stored.currentMethod()).isEqualTo(ContactMethod.SPREADSHEET);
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

        mockMvc.perform(validPost().param("currentMethod", "OTHER_APP").param("otherApp", " Fintonic ")
                .param("otherAppsFeedback", " Demasiados anuncios. ")).andExpect(redirectedUrl("/contacto?sent"));

        Submission stored = submitted();
        assertThat(stored.otherApp()).isEqualTo("Fintonic");
        assertThat(stored.otherAppsFeedback()).isEqualTo("Demasiados anuncios.");
    }

    // ---- validation -------------------------------------------------------------------------

    @Test
    void missingRequiredAnswersShowTheFormAgainAndStoreNothing() throws Exception {
        clock.advance(Duration.ofSeconds(20));

        String html = mockMvc.perform(validPost().param("name", "   ").param("contact", "")
                        .param("currentMethod", "").param("wish", " "))
                .andExpect(status().isOk()).andExpect(view().name("contact"))
                .andExpect(model().attributeHasFieldErrors("form", "name", "contact", "currentMethod", "wish"))
                .andReturn().getResponse().getContentAsString();

        assertThat(html).contains("Completá este campo.").contains("Elegí una opción.");
        verify(requests, never()).submit(any(), any());
    }

    @Test
    void anUnknownOptionIsRejectedLikeAMissingOne() throws Exception {
        clock.advance(Duration.ofSeconds(20));

        mockMvc.perform(validPost().param("currentMethod", "CRYPTO"))
                .andExpect(status().isOk())
                .andExpect(model().attributeHasFieldErrorCode("form", "currentMethod", "contact.error.chooseOne"));
        verify(requests, never()).submit(any(), any());
    }

    @Test
    void overlongAnswersAreRejectedWithTheLimit() throws Exception {
        clock.advance(Duration.ofSeconds(20));

        String html = mockMvc.perform(validPost().param("name", "n".repeat(101)).param("contact", "c".repeat(201))
                        .param("currentMethod", "OTHER_APP").param("otherApp", "o".repeat(101))
                        .param("otherAppsFeedback", "f".repeat(2001)).param("wish", "w".repeat(2001)))
                .andExpect(status().isOk())
                .andExpect(model().attributeHasFieldErrors("form", "name", "contact", "otherApp",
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

    // ---- bots ---------------------------------------------------------------------------------

    @Test
    void aFilledHoneypotIsThankedButNothingIsStored() throws Exception {
        clock.advance(Duration.ofSeconds(20));

        mockMvc.perform(validPost().param("website", "https://spam.example"))
                .andExpect(redirectedUrl("/contacto?sent"));

        verify(requests, never()).submit(any(), any());
    }

    @Test
    void aSubmissionFasterThanTheMinimumFillTimeIsThankedButNothingIsStored() throws Exception {
        clock.advance(Duration.ofMillis(2999));

        mockMvc.perform(validPost()).andExpect(redirectedUrl("/contacto?sent"));

        verify(requests, never()).submit(any(), any());
    }

    @Test
    void aDirectPostThatNeverLoadedTheFormIsThankedButNothingIsStored() throws Exception {
        clock.advance(Duration.ofSeconds(20));

        mockMvc.perform(validPost().session(new MockHttpSession())).andExpect(redirectedUrl("/contacto?sent"));
        mockMvc.perform(post("/contacto").with(from(ADDRESS)).param("name", "Ana").param("contact", "x")
                .param("currentMethod", "NONE").param("wish", "y")).andExpect(redirectedUrl("/contacto?sent"));

        verify(requests, never()).submit(any(), any());
    }

    @Test
    void aTamperedRenderTimeIsTreatedAsMissing() throws Exception {
        clock.advance(Duration.ofSeconds(20));
        session.setAttribute(ContactController.RENDERED_AT, "2020-01-01T00:00:00Z");

        mockMvc.perform(validPost()).andExpect(redirectedUrl("/contacto?sent"));

        verify(requests, never()).submit(any(), any());
    }

    // ---- per-address limit ----------------------------------------------------------------------

    @Test
    void theSixthRequestInAnHourFromOneAddressIsRefusedFriendlyAndNotStored() throws Exception {
        clock.advance(Duration.ofSeconds(20));
        for (int i = 0; i < ContactController.SUBMIT_LIMIT; i++) {
            mockMvc.perform(validPost()).andExpect(redirectedUrl("/contacto?sent"));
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
        clock.advance(ContactController.WINDOW);
        mockMvc.perform(validPost()).andExpect(redirectedUrl("/contacto?sent"));
        verify(requests, times(2)).submit(any(), any());
    }

    @Test
    void invalidAndBotSubmissionsDoNotUseUpTheLimit() throws Exception {
        clock.advance(Duration.ofSeconds(20));
        for (int i = 0; i < 10; i++) {
            mockMvc.perform(validPost().param("wish", ""));
            mockMvc.perform(validPost().param("website", "x"));
        }

        mockMvc.perform(validPost()).andExpect(redirectedUrl("/contacto?sent"));
        verify(requests).submit(any(), any());
    }
}
