package com.misfinanzas.expensetracker.integration;

import com.misfinanzas.expensetracker.extraction.ReceiptExtractionService;
import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.support.Owners;
import com.misfinanzas.expensetracker.support.TestUsers;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The dashboard carries a hidden "Install the app" card that app.js reveals only on devices that can install
 * the PWA; the server renders it the same way for every signed-in user and never on public pages.
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:InstallAppCardIntegrationTest;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
@Transactional
class InstallAppCardIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository userRepository;

    @MockitoBean
    private ReceiptExtractionService receiptExtractor;

    private long userId;

    @BeforeEach
    void createOwner() {
        userId = Owners.create(userRepository, "owner@example.com");
    }

    private String page(MockHttpServletRequestBuilder request) throws Exception {
        return mockMvc.perform(request).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    @Test
    void theDashboardRendersTheCardHiddenWithItsHooksAndSpanishCopy() throws Exception {
        String html = page(get("/dashboard").with(user(TestUsers.principal(userId))));

        assertThat(html)
                .contains("<section class=\"card install-card\" data-install-card hidden "
                        + "aria-labelledby=\"install-card-title\">")
                .contains("<h2 id=\"install-card-title\" class=\"card-title\">Instalá la app</h2>")
                .contains("Abrila desde la pantalla de inicio como cualquier otra app")
                .contains("<p data-install-variant=\"ios\" hidden>Tocá Compartir → Agregar a pantalla de inicio.</p>")
                .contains("<p data-install-variant=\"ios-other\" hidden>Para instalarla, abrí esta página en Safari")
                .containsPattern("<button type=\"button\" class=\"button button-primary button-small\" "
                        + "data-install-variant=\"android\"\\s+data-install-button hidden>Instalar</button>")
                .containsPattern("<button type=\"button\" class=\"button button-ghost button-small\" data-install-dismiss\\s+"
                        + "aria-label=\"Ahora no: ocultar el aviso para instalar la app\">Ahora no</button>");
    }

    @Test
    void theCardIsTranslatedForItalianUsers() throws Exception {
        String html = page(get("/dashboard").with(user(TestUsers.principal(userId))).cookie(new Cookie("lang", "it")));

        assertThat(html)
                .contains("data-install-card hidden")
                .contains(">Installa l&#39;app</h2>")
                .contains("Tocca Condividi → Aggiungi alla schermata Home.")
                .contains(">Non ora</button>");
    }

    @Test
    void theCardAddsNoInlineCodeToTheDashboard() throws Exception {
        assertThat(page(get("/dashboard").with(user(TestUsers.principal(userId)))))
                .doesNotContainPattern("<script(?![^>]*\\ssrc=)[^>]*>")
                .doesNotContain(" style=\"")
                .doesNotContainPattern("\\son[a-z]+=\"");
    }

    @Test
    void anAnonymousVisitorToTheLandingPageDoesNotGetTheCard() throws Exception {
        assertThat(page(get("/")))
                .doesNotContain("data-install-card")
                .doesNotContain("install-card")
                .doesNotContain("Instalá la app");
    }
}
