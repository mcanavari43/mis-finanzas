package com.misfinanzas.expensetracker.integration;

import com.misfinanzas.expensetracker.extraction.ReceiptExtractionService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** With {@code app.contact-telegram-url} set, the landing page and the privacy notice offer a Telegram contact. */
@SpringBootTest(properties = "app.contact-telegram-url=https://t.me/misfinanzas_contacto")
@AutoConfigureMockMvc
class LandingContactLinkIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private ReceiptExtractionService receiptExtractor;

    @Test
    void theTelegramButtonLinksToTheConfiguredAddress() throws Exception {
        String html = mockMvc.perform(get("/")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(html).containsPattern(
                "<a[^>]*href=\"https://t\\.me/misfinanzas_contacto\"[^>]*>\\s*(<[^>]+>\\s*)*Escribime por Telegram");
        assertThat(html).contains("rel=\"noopener noreferrer\"");
    }

    @Test
    void theHeroOffersAShortcutToTheContactSection() throws Exception {
        String html = mockMvc.perform(get("/")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(html).containsPattern("<a[^>]*href=\"#contact\"[^>]*>Quiero usarla</a>")
                .containsPattern("<a class=\"button button-primary\" href=\"#contact\"")
                .containsPattern("<a[^>]*class=\"button button-outline\"[^>]*href=\"#tour\"")
                .containsPattern("<section[^>]*id=\"contact\"");
    }

    @Test
    void thePrivacyNoticeNamesTheSameTelegramContact() throws Exception {
        String html = mockMvc.perform(get("/privacidad")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(html).containsPattern("<a[^>]*href=\"https://t\\.me/misfinanzas_contacto\"[^>]*>")
                .doesNotContain("contacta con el administrador que te invitó");
    }
}
