package com.misfinanzas.expensetracker.integration;

import com.misfinanzas.expensetracker.domain.AiProvider;
import com.misfinanzas.expensetracker.repository.UserAiSettingsRepository;
import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.security.SecretCipher;
import com.misfinanzas.expensetracker.security.SecretCipherException;
import com.misfinanzas.expensetracker.support.Owners;
import com.misfinanzas.expensetracker.support.TestUsers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The AI settings page through the real stack: the key is stored encrypted and
 * bound to its owner, only a masked hint comes back, users never see each
 * other's settings, and the key never reaches the logs even with verbose
 * logging on.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:AiSettingsFlowIntegrationTest;DB_CLOSE_DELAY=-1",
        "logging.level.com.misfinanzas=TRACE",
        "logging.level.org.springframework.web=TRACE",
        "logging.level.org.springframework.security=DEBUG",
        "logging.level.org.hibernate.SQL=DEBUG",
        "logging.level.org.hibernate.orm.jdbc.bind=TRACE"})
@AutoConfigureMockMvc
@Transactional
@ExtendWith(OutputCaptureExtension.class)
class AiSettingsFlowIntegrationTest {

    private static final String KEY = "sk-or-v1-SECRETKEY0123456789";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository users;

    @Autowired
    private UserAiSettingsRepository settings;

    @Autowired
    private SecretCipher cipher;

    @Autowired
    private JdbcTemplate jdbc;

    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager entityManager;

    private long ana;
    private long ben;

    @BeforeEach
    void twoUsers() {
        ana = Owners.create(users, "ana@example.com");
        ben = Owners.create(users, "ben@example.com");
    }

    private void saveKey(long userId, String provider, String key) throws Exception {
        mockMvc.perform(post("/settings/ai").with(csrf()).with(user(TestUsers.principal(userId)))
                        .param("provider", provider).param("apiKey", key))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/settings"));
        entityManager.flush();
        entityManager.clear();
    }

    @Test
    void theKeyIsStoredAsCiphertextBoundToItsOwnerAndProvider() throws Exception {
        saveKey(ana, "GEMINI", KEY);

        String stored = jdbc.queryForObject("SELECT api_key_ciphertext FROM user_ai_settings WHERE user_id = ?",
                String.class, ana);
        assertThat(stored).startsWith("v1:").doesNotContain(KEY);
        assertThat(cipher.decrypt(stored, ana, AiProvider.GEMINI).reveal()).isEqualTo(KEY);
        assertThatThrownBy(() -> cipher.decrypt(stored, ben, AiProvider.GEMINI))
                .isInstanceOf(SecretCipherException.class);
        assertThatThrownBy(() -> cipher.decrypt(stored, ana, AiProvider.OPENROUTER))
                .isInstanceOf(SecretCipherException.class);
        assertThat(jdbc.queryForObject("SELECT key_hint FROM user_ai_settings WHERE user_id = ?", String.class, ana))
                .isEqualTo("6789");
    }

    @Test
    void thePageShowsOnlyTheMaskedHintAfterwards() throws Exception {
        saveKey(ana, "OPENROUTER", KEY);

        mockMvc.perform(get("/settings").with(user(TestUsers.principal(ana))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("••••6789")))
                .andExpect(content().string(not(containsString(KEY))))
                .andExpect(content().string(not(containsString("SECRETKEY"))));
    }

    @Test
    void aBlankKeyKeepsTheStoredCiphertextAndUpdatesNothing() throws Exception {
        saveKey(ana, "GEMINI", KEY);
        String before = jdbc.queryForObject("SELECT api_key_ciphertext FROM user_ai_settings WHERE user_id = ?",
                String.class, ana);

        saveKey(ana, "GEMINI", "");

        assertThat(jdbc.queryForObject("SELECT api_key_ciphertext FROM user_ai_settings WHERE user_id = ?",
                String.class, ana)).isEqualTo(before);
    }

    @Test
    void replacingTheKeyKeepsASingleRow() throws Exception {
        saveKey(ana, "GEMINI", KEY);
        saveKey(ana, "OPENROUTER", "or-ANOTHERKEY-ABCDEF-4321");

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM user_ai_settings WHERE user_id = ?", Integer.class,
                ana)).isEqualTo(1);
        assertThat(settings.findByUserId(ana).orElseThrow().getProvider()).isEqualTo(AiProvider.OPENROUTER);
        assertThat(settings.findByUserId(ana).orElseThrow().getKeyHint()).isEqualTo("4321");
    }

    @Test
    void switchingProviderWithoutANewKeyKeepsTheOldRowAndShowsAnError() throws Exception {
        saveKey(ana, "GEMINI", KEY);

        mockMvc.perform(post("/settings/ai").with(csrf()).with(user(TestUsers.principal(ana)))
                        .param("provider", "OPENROUTER").param("apiKey", ""))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Para cambiar de proveedor")));

        assertThat(settings.findByUserId(ana).orElseThrow().getProvider()).isEqualTo(AiProvider.GEMINI);
    }

    @Test
    void usersNeverSeeOrTouchEachOthersSettings() throws Exception {
        saveKey(ana, "GEMINI", KEY);

        mockMvc.perform(get("/settings").with(user(TestUsers.principal(ben))))
                .andExpect(status().isOk())
                .andExpect(content().string(not(containsString("6789"))))
                .andExpect(content().string(containsString("Todavía no has guardado ninguna clave")));
        mockMvc.perform(post("/settings/ai/delete").with(csrf()).with(user(TestUsers.principal(ben))))
                .andExpect(status().is3xxRedirection());

        assertThat(settings.findByUserId(ana)).isPresent();
        assertThat(settings.findByUserId(ben)).isEmpty();
    }

    @Test
    void deletingRemovesTheKey() throws Exception {
        saveKey(ana, "GEMINI", KEY);

        mockMvc.perform(post("/settings/ai/delete").with(csrf()).with(user(TestUsers.principal(ana))))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/settings"));

        assertThat(settings.findByUserId(ana)).isEmpty();
        mockMvc.perform(get("/settings").with(user(TestUsers.principal(ana))))
                .andExpect(content().string(not(containsString("6789"))));
    }

    @Test
    void anonymousVisitorsAreSentToTheLoginPage() throws Exception {
        mockMvc.perform(get("/settings")).andExpect(status().is3xxRedirection());
        mockMvc.perform(post("/settings/ai").with(csrf()).param("provider", "GEMINI").param("apiKey", KEY))
                .andExpect(status().is3xxRedirection());

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM user_ai_settings", Integer.class)).isZero();
    }

    @Test
    void theKeyNeverReachesTheLogsOnAnyPath(CapturedOutput output) throws Exception {
        saveKey(ana, "GEMINI", KEY);
        mockMvc.perform(post("/settings/ai").with(csrf()).with(user(TestUsers.principal(ana)))
                        .param("provider", "GEMINI").param("apiKey", "short"));
        mockMvc.perform(post("/settings/ai").with(csrf()).with(user(TestUsers.principal(ana)))
                        .param("provider", "GEMINI").param("apiKey", "has a space SECRETKEY0123456789"));
        mockMvc.perform(post("/settings/ai").with(csrf()).with(user(TestUsers.principal(ana)))
                        .param("provider", "CLAUDE").param("apiKey", KEY));
        mockMvc.perform(post("/settings/ai").with(user(TestUsers.principal(ana)))
                        .param("provider", "GEMINI").param("apiKey", KEY));
        mockMvc.perform(get("/settings").with(user(TestUsers.principal(ana))));
        mockMvc.perform(post("/settings/ai/delete").with(csrf()).with(user(TestUsers.principal(ana))));

        assertThat(output.getAll()).doesNotContain(KEY).doesNotContain("SECRETKEY");
    }

    @Test
    void thePageExplainsHowToGetAKeyFromEachProvider() throws Exception {
        String html = mockMvc.perform(get("/settings").with(user(TestUsers.principal(ana))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        assertThat(html)
                .contains("<details class=\"key-guide\"")
                .contains("¿Cómo consigo mi clave?")
                .containsPattern("<a[^>]*href=\"https://aistudio\\.google\\.com/apikey\"[^>]*target=\"_blank\""
                        + "[^>]*rel=\"noopener noreferrer\"")
                .containsPattern("<a[^>]*href=\"https://openrouter\\.ai/keys\"[^>]*target=\"_blank\""
                        + "[^>]*rel=\"noopener noreferrer\"")
                .contains("Google Gemini")
                .contains("OpenRouter")
                .doesNotContainPattern("<script(?![^>]*\\ssrc=)[^>]*>")
                .doesNotContain(" style=\"")
                .doesNotContainPattern("\\son[a-z]+=\"");
    }

    @Test
    void theKeyGuideIsTranslatedIntoItalian() throws Exception {
        mockMvc.perform(get("/settings").with(user(TestUsers.principal(ana))).header("Accept-Language", "it-IT"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Come ottengo la mia chiave?")));
    }
}
