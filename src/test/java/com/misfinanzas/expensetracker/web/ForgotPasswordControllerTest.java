package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.service.PasswordResetRequestService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.context.MessageSourceAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

/**
 * The "forgot password" page in isolation (security filters off; the real chain and CSRF are exercised in
 * {@code ForgotPasswordIntegrationTest}). The clock is controlled by the test, so the minimum fill time and the
 * hourly limits are checked without waiting.
 */
@WebMvcTest(ForgotPasswordController.class)
@AutoConfigureMockMvc(addFilters = false)
@ImportAutoConfiguration(MessageSourceAutoConfiguration.class)
class ForgotPasswordControllerTest {

    private static final String ADDRESS = "203.0.113.7";
    private static final String SENT = "/forgot-password?sent";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private MutableClock clock;

    @MockitoBean
    private PasswordResetRequestService resets;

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
        clock.advance(Duration.ofDays(1)); // a fresh hour for the limits in every test
        session = new MockHttpSession();
        mockMvc.perform(get("/forgot-password").session(session)).andExpect(status().isOk());
        clock.advance(Duration.ofSeconds(10)); // longer than any person needs, shorter than the limits
        clearInvocations(resets);
    }

    private static RequestPostProcessor from(String address) {
        return request -> {
            request.setRemoteAddr(address);
            return request;
        };
    }

    /** A POST from a form that was rendered a moment ago: every submission uses up its render instant. */
    private MockHttpServletRequestBuilder validPost(String email) throws Exception {
        MockHttpSession rendered = new MockHttpSession();
        mockMvc.perform(get("/forgot-password").session(rendered)).andExpect(status().isOk());
        clock.advance(Duration.ofSeconds(10));
        return post("/forgot-password").session(rendered).with(from(ADDRESS)).param("email", email)
                .param("website", "");
    }

    // ---- the page ---------------------------------------------------------------------------

    @Test
    void theFormAsksOnlyForTheEmailAndHasAHiddenHoneypot() throws Exception {
        String html = mockMvc.perform(get("/forgot-password")).andExpect(status().isOk())
                .andExpect(view().name("forgot-password")).andReturn().getResponse().getContentAsString();

        assertThat(html).contains("Recuperar tu contraseña").contains("Correo electrónico")
                .containsPattern("<input id=\"email\"[^>]*type=\"email\"")
                .containsPattern("<div class=\"contact-hp\" aria-hidden=\"true\">")
                .containsPattern("<input id=\"website\" type=\"text\" name=\"website\" tabindex=\"-1\"")
                .contains("name=\"robots\" content=\"noindex, nofollow\"");
    }

    @Test
    void theFormIsInItalianForAnItalianVisitor() throws Exception {
        String html = mockMvc.perform(get("/forgot-password").locale(Locale.ITALIAN).header("Accept-Language", "it"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        assertThat(html).contains("Recupera la password").doesNotContain("Recuperar tu contraseña");
    }

    @Test
    void theConfirmationReplacesTheFormAndPromisesNothingAboutTheAccount() throws Exception {
        String html = mockMvc.perform(get("/forgot-password").param("sent", "")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(html).contains("Si existe una cuenta con ese correo, te enviamos un enlace").doesNotContain("action=\"/forgot-password\"");
    }

    @Test
    void openingTheFormRemembersWhenItWasRendered() {
        assertThat(session.getAttribute(ForgotPasswordController.RENDERED_AT)).isNotNull();
    }

    // ---- a real visitor ---------------------------------------------------------------------

    @Test
    void anAddressIsPassedOnNormalizedWithTheVisitorsLanguage() throws Exception {
        mockMvc.perform(validPost("  Ana@Example.COM ").locale(Locale.ITALIAN)).andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(SENT));

        verify(resets).request(eq("ana@example.com"), eq(Locale.ITALIAN));
    }

    @Test
    void theAnswerIsTheSameForAnyAddress() throws Exception {
        mockMvc.perform(validPost("known@example.com")).andExpect(redirectedUrl(SENT));
        mockMvc.perform(validPost("unknown@example.com")).andExpect(redirectedUrl(SENT));

        verify(resets, times(2)).request(any(), any());
    }

    @Test
    void aBlankOrMalformedAddressComesBackWithAMessageAndNothingIsSent() throws Exception {
        for (String email : new String[] {"", "   ", "not-an-email", "a@b"}) {
            String html = mockMvc.perform(validPost(email)).andExpect(status().isOk())
                    .andExpect(view().name("forgot-password")).andReturn().getResponse().getContentAsString();
            assertThat(html).contains("Introducí un correo electrónico válido.");
        }

        verify(resets, never()).request(any(), any());
    }

    // ---- anti-spam --------------------------------------------------------------------------

    @Test
    void aFilledHoneypotIsThankedAndDropped() throws Exception {
        mockMvc.perform(validPost("ana@example.com").param("website", "http://spam.example"))
                .andExpect(redirectedUrl(SENT));

        verify(resets, never()).request(any(), any());
    }

    @Test
    void aSubmissionFasterThanAPersonIsThankedAndDropped() throws Exception {
        MockHttpSession fresh = new MockHttpSession();
        mockMvc.perform(get("/forgot-password").session(fresh)).andExpect(status().isOk());

        mockMvc.perform(post("/forgot-password").session(fresh).with(from(ADDRESS)).param("email", "ana@example.com"))
                .andExpect(redirectedUrl(SENT));

        verify(resets, never()).request(any(), any());
    }

    @Test
    void aSubmissionWithNoRenderedFormComesBackWithANoteToTryAgain() throws Exception {
        String html = mockMvc.perform(post("/forgot-password").with(from(ADDRESS)).param("email", "ana@example.com"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        assertThat(html).contains("Pasó mucho tiempo desde que abriste el formulario");
        verify(resets, never()).request(any(), any());
    }

    @Test
    void anAddressOverTheHourlyLimitGetsTheFriendlyMessageAndNothingMoreIsSent() throws Exception {
        for (int i = 0; i < ForgotPasswordController.ADDRESS_LIMIT; i++) {
            mockMvc.perform(validPost("person" + i + "@example.com")).andExpect(redirectedUrl(SENT));
        }
        clearInvocations(resets);

        String html = mockMvc.perform(validPost("another@example.com")).andExpect(status().isTooManyRequests())
                .andReturn().getResponse().getContentAsString();

        assertThat(html).contains("Llegaron varios pedidos desde tu conexión");
        verify(resets, never()).request(any(), any());
    }

    @Test
    void theLimitFreesUpAfterAnHour() throws Exception {
        for (int i = 0; i < ForgotPasswordController.ADDRESS_LIMIT; i++) {
            mockMvc.perform(validPost("person" + i + "@example.com"));
        }
        clock.advance(Duration.ofMinutes(61));

        mockMvc.perform(validPost("another@example.com")).andExpect(redirectedUrl(SENT));
    }

    @Test
    void anEmailOverItsOwnHourlyLimitIsSilentlyDroppedLooksLikeAnyOtherAndDoesNotCostTheVisitorAnything()
            throws Exception {
        for (int i = 0; i < ForgotPasswordController.EMAIL_LIMIT; i++) {
            mockMvc.perform(validPost("ana@example.com").with(from("198.51.100." + i))).andExpect(redirectedUrl(SENT));
        }
        verify(resets, times(ForgotPasswordController.EMAIL_LIMIT)).request(eq("ana@example.com"), any());
        clearInvocations(resets);

        mockMvc.perform(validPost("ana@example.com").with(from("198.51.100.99"))).andExpect(redirectedUrl(SENT));

        verify(resets, never()).request(any(), any());
    }

    @Test
    void theEmailLimitDoesNotDependOnTheCaseOrSpacesOfTheAddress() throws Exception {
        for (int i = 0; i < ForgotPasswordController.EMAIL_LIMIT; i++) {
            mockMvc.perform(validPost(" ANA@example.com").with(from("198.51.100." + i)));
        }
        clearInvocations(resets);

        mockMvc.perform(validPost("ana@EXAMPLE.com").with(from("198.51.100.99"))).andExpect(redirectedUrl(SENT));

        verify(resets, never()).request(any(), any());
    }

    @Test
    void aWholeIpv6SlashSixtyFourSharesOneAddressLimit() throws Exception {
        for (int i = 0; i < ForgotPasswordController.ADDRESS_LIMIT; i++) {
            mockMvc.perform(validPost("person" + i + "@example.com").with(from("2001:db8:1:2::" + (i + 1))));
        }

        mockMvc.perform(validPost("another@example.com").with(from("2001:db8:1:2:ffff::9")))
                .andExpect(status().isTooManyRequests());
    }

    @Test
    void aFloodOfDistinctAddressesCannotEvictTheEmailCounters() throws Exception {
        // Tiny tables on purpose: each limiter forgets its least recently used key past 2 keys.
        ForgotPasswordController small = new ForgotPasswordController(resets, clock, 0, 2);
        for (int i = 0; i < 2; i++) {
            submit(small, "ana@example.com", "198.51.100." + i);
        }
        for (int i = 10; i < 16; i++) {
            submit(small, "other@example.com", "198.51.100." + i);
        }
        clearInvocations(resets);

        submit(small, "ana@example.com", "198.51.100.50");
        submit(small, "ana@example.com", "198.51.100.51");

        verify(resets, times(1)).request(eq("ana@example.com"), any());
    }

    private void submit(ForgotPasswordController controller, String email, String address) {
        org.springframework.mock.web.MockHttpServletRequest request = new org.springframework.mock.web.MockHttpServletRequest();
        request.setRemoteAddr(address);
        request.getSession().setAttribute(ForgotPasswordController.RENDERED_AT, clock.instant().minusSeconds(10));
        controller.submit(email, "", request, new org.springframework.mock.web.MockHttpServletResponse(), Locale.ENGLISH,
                new org.springframework.ui.ExtendedModelMap());
    }
}
