package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.service.ContactRequestService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.context.MessageSourceAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;

/**
 * The {@code access-request-sent} event, with analytics enabled: only a real stored submission flashes it, it
 * survives the redirect to {@code /contacto?sent}, and a refresh or a direct visit renders no event.
 */
@WebMvcTest({ContactController.class, ContactSentController.class})
@AutoConfigureMockMvc(addFilters = false)
@ImportAutoConfiguration(MessageSourceAutoConfiguration.class)
@Import(ContactAnalyticsEventTest.Config.class)
class ContactAnalyticsEventTest {

    private static final String META = "<meta name=\"analytics-event\" content=\"access-request-sent\"";
    private static final Instant START = Instant.parse("2026-10-14T10:00:00Z");

    @TestConfiguration
    static class Config {
        @Bean
        AnalyticsSettings analyticsSettings() {
            return AnalyticsSettings.of("https://analytics.example.org", "123e4567-e89b-12d3-a456-426614174000",
                    "finanzas.example.org");
        }

        @Bean
        Clock clock() {
            return new Clock() {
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
            };
        }
    }

    private static volatile Instant now = START;

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private ContactRequestService requests;

    private MockHttpSession session;

    @BeforeEach
    void openTheForm() throws Exception {
        now = START;
        session = new MockHttpSession();
        mockMvc.perform(get("/contacto").session(session));
    }

    private MockHttpServletRequestBuilder submission(String name, String honeypot) {
        return post("/contacto").session(session).param("name", name).param("contactChannel", "EMAIL")
                .param("contactEmail", "ana@example.com").param("currentMethods", "PAPER")
                .param("wish", "A budget alert.").param("website", honeypot);
    }

    private String sentPage() throws Exception {
        return mockMvc.perform(get("/contacto").param("sent", "").session(session)).andReturn().getResponse()
                .getContentAsString();
    }

    @Test
    void aRealSubmissionFlashesTheEventWhichRendersOnTheThankYouOnceOnly() throws Exception {
        now = START.plus(Duration.ofSeconds(20));

        mockMvc.perform(submission("Ana", "")).andExpect(redirectedUrl("/contacto?sent"))
                .andExpect(flash().attribute("analyticsEvent", "access-request-sent"));
        assertThat(sentPage()).contains(META);
        assertThat(sentPage()).doesNotContain("analytics-event");
    }

    @Test
    void theHoneypotAndTheTooFastFakeSuccessesFlashNothing() throws Exception {
        now = START.plus(Duration.ofSeconds(20));
        mockMvc.perform(submission("Bot", "http://spam.example")).andExpect(redirectedUrl("/contacto?sent"))
                .andExpect(flash().attributeCount(0));
        assertThat(sentPage()).doesNotContain("analytics-event");

        mockMvc.perform(get("/contacto").session(session));
        mockMvc.perform(submission("Fast", "")).andExpect(redirectedUrl("/contacto?sent"))
                .andExpect(flash().attributeCount(0));
        assertThat(sentPage()).doesNotContain("analytics-event");
    }

    @Test
    void aRejectedSubmissionFlashesNothing() throws Exception {
        now = START.plus(Duration.ofSeconds(20));

        mockMvc.perform(submission("   ", "")).andExpect(flash().attributeCount(0));
    }

    @Test
    void aDirectVisitToTheThankYouRendersNoEvent() throws Exception {
        assertThat(mockMvc.perform(get("/contacto").param("sent", "")).andReturn().getResponse()
                .getContentAsString()).doesNotContain("analytics-event");
        verify(requests, org.mockito.Mockito.never()).submit(any(), any());
    }
}
