package com.misfinanzas.expensetracker.integration;

import com.misfinanzas.expensetracker.extraction.ReceiptExtractionService;
import com.misfinanzas.expensetracker.support.TestUsers;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

/**
 * The bare domain shows anonymous visitors a public landing page with a guided
 * tour; signed-in users still go straight to the dashboard.
 */
@SpringBootTest
@AutoConfigureMockMvc
class LandingPageIntegrationTest {

    static final String[] SCREENSHOTS = {"dashboard", "ledger", "scan", "budgets", "insights"};

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private ReceiptExtractionService receiptExtractor;

    private String landing() throws Exception {
        return mockMvc.perform(get("/")).andExpect(status().isOk()).andExpect(view().name("landing"))
                .andReturn().getResponse().getContentAsString();
    }

    @Test
    void anAnonymousVisitorSeesTheLandingPageWithTheBetaNoticeAndTheTour() throws Exception {
        String html = landing();

        assertThat(html)
                .contains("<title>Mis Finanzas · Tus gastos e ingresos, bajo control</title>")
                .contains("name=\"description\"")
                .contains("class=\"badge-beta\"")
                .contains("Beta gratuita por invitación. Puede cambiar o cerrarse.")
                .contains("href=\"/login\"");
        assertThat(count(html, "class=\"tour-step\"")).isEqualTo(6);
    }

    @Test
    void quieroUsarlaIsThePrimaryActionAndLeadsToTheContactPage() throws Exception {
        assertThat(landing())
                .containsPattern("<a class=\"button button-primary\" href=\"/contacto\">Quiero usarla</a>")
                .containsPattern("<a class=\"button button-outline\" href=\"#tour\"");
    }

    @Test
    void theLandingHasNoTelegramContactAnyMore() throws Exception {
        assertThat(landing()).doesNotContainIgnoringCase("telegram").doesNotContain("t.me")
                .doesNotContain("id=\"contact\"").doesNotContain("href=\"#contact\"");
    }

    @Test
    void theOpenGraphImageIsAnAbsoluteUrlOnThePublicAddress() throws Exception {
        assertThat(landing())
                .contains("property=\"og:title\"")
                .contains("property=\"og:image\" content=\"http://localhost:8080/landing/dashboard-light.webp\"");
    }

    @Test
    void theLandingPageWorksUnderTheSelfOnlyCspWithoutInlineCode() throws Exception {
        assertThat(landing())
                .doesNotContainPattern("<script(?![^>]*\\ssrc=)[^>]*>")
                .doesNotContain(" style=\"")
                .doesNotContainPattern("\\son[a-z]+=\"")
                .doesNotContain("data:")
                .doesNotContain("demo-banner")
                .doesNotContain("class=\"tabbar\"");
    }

    @Test
    void everyScreenshotHasAnAltTextFromTheBundles() throws Exception {
        String html = landing();
        for (String name : SCREENSHOTS) {
            Matcher img = Pattern.compile("<img[^>]*src=\"/landing/" + name + "-light[^\"]*\"[^>]*>").matcher(html);
            assertThat(img.find()).as(name).isTrue();
            assertThat(img.group()).as(name).containsPattern("alt=\"[^\"]{10,}\"");
        }
    }

    @Test
    void theLandingImagesAreServedToAnonymousVisitors() throws Exception {
        for (String name : SCREENSHOTS) {
            for (String scheme : new String[] {"light", "dark"}) {
                mockMvc.perform(get("/landing/" + name + "-" + scheme + ".webp"))
                        .andExpect(status().isOk());
            }
        }
    }

    @Test
    void aSignedInUserIsStillSentToTheDashboard() throws Exception {
        mockMvc.perform(get("/").with(user(TestUsers.principal(1))))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/dashboard"));
    }

    @Test
    void otherPagesStillSendAnAnonymousVisitorToTheLogin() throws Exception {
        for (String path : new String[] {"/dashboard", "/transactions", "/settings"}) {
            mockMvc.perform(get(path)).andExpect(status().is3xxRedirection())
                    .andExpect(redirectedUrl("http://localhost/login"));
        }
    }

    @Test
    void theLoginPageLinksBackToTheLandingPage() throws Exception {
        String html = mockMvc.perform(get("/login")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(html).containsPattern("<a[^>]*href=\"/\"[^>]*>Qué es Mis Finanzas</a>");
    }

    private static int count(String haystack, String needle) {
        return haystack.split(Pattern.quote(needle), -1).length - 1;
    }
}
