package com.misfinanzas.expensetracker.security;

import com.misfinanzas.expensetracker.domain.User;
import com.misfinanzas.expensetracker.domain.UserRole;
import com.misfinanzas.expensetracker.repository.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestBuilders.formLogin;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * An ADMIN account is admin-only: it lands on /admin after signing in, the finance app answers it with a redirect
 * to /admin, the chrome shows no finance navigation, the settings page keeps only the password form, and signing
 * in gives it no finance data. USER and anonymous requests are unaffected.
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:AdminOnlyAccountIT;MODE=PostgreSQL;"
        + "DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
class AdminOnlyAccountIT {

    private static final String PASSWORD = "correct-horse-battery";
    private static final String ADMIN_EMAIL = "boss@example.com";
    private static final String USER_EMAIL = "ana@example.com";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository users;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private JdbcTemplate jdbc;

    private AppUserPrincipal admin;
    private AppUserPrincipal ana;

    @BeforeEach
    void seed() {
        cleanUp();
        long boss = users.saveAndFlush(new User(ADMIN_EMAIL, passwordEncoder.encode(PASSWORD), UserRole.ADMIN,
                Instant.now())).getId();
        long anaId = users.saveAndFlush(new User(USER_EMAIL, passwordEncoder.encode(PASSWORD), UserRole.USER,
                Instant.now())).getId();
        admin = new AppUserPrincipal(boss, ADMIN_EMAIL, "{noop}unused", UserRole.ADMIN, true);
        ana = new AppUserPrincipal(anaId, USER_EMAIL, "{noop}unused", UserRole.USER, true);
    }

    @AfterEach
    void cleanUp() {
        jdbc.update("DELETE FROM user_ai_settings");
        jdbc.update("DELETE FROM transactions");
        jdbc.update("DELETE FROM category_budgets");
        jdbc.update("DELETE FROM categories");
        jdbc.update("DELETE FROM persistent_logins");
        jdbc.update("DELETE FROM users");
    }

    /** The login POST inside a session that already holds a saved request. */
    private static MockHttpServletRequestBuilder signIn(String email, MockHttpSession session) {
        return post("/login").session(session).with(csrf()).param("email", email).param("password", PASSWORD);
    }

    // ---- landing after login --------------------------------------------------------------

    @Test
    void anAdminLandsOnTheAdminHomeAfterSigningIn() throws Exception {
        mockMvc.perform(formLogin().user("email", ADMIN_EMAIL).password(PASSWORD))
                .andExpect(status().isFound()).andExpect(redirectedUrl("/admin"));
    }

    @Test
    void aUserLandsOnTheDashboardAfterSigningIn() throws Exception {
        mockMvc.perform(formLogin().user("email", USER_EMAIL).password(PASSWORD))
                .andExpect(status().isFound()).andExpect(redirectedUrl("/dashboard"));
    }

    @Test
    void aSavedRequestToAFinancePageDoesNotTakeAnAdminThere() throws Exception {
        MockHttpSession session = new MockHttpSession();
        mockMvc.perform(get("/transactions").session(session)).andExpect(redirectedUrl("http://localhost/login"));

        mockMvc.perform(signIn(ADMIN_EMAIL, session))
                .andExpect(status().isFound()).andExpect(redirectedUrl("/admin"));
    }

    @Test
    void aSavedRequestStillTakesAUserToTheirPage() throws Exception {
        MockHttpSession session = new MockHttpSession();
        mockMvc.perform(get("/transactions").session(session)).andExpect(redirectedUrl("http://localhost/login"));

        mockMvc.perform(signIn(USER_EMAIL, session))
                .andExpect(status().isFound()).andExpect(redirectedUrl("http://localhost/transactions?continue"));
    }

    // ---- the finance app is off-limits ----------------------------------------------------

    @ParameterizedTest
    @ValueSource(strings = {"/dashboard", "/transactions", "/transactions/new", "/customize", "/insights", "/upload",
            "/", "/categories", "/budgets", "/some-future-finance-page"})
    void anAdminIsSentToTheAdminHomeFromEveryFinancePage(String path) throws Exception {
        mockMvc.perform(get(path).with(user(admin)))
                .andExpect(status().isFound()).andExpect(redirectedUrl("/admin"));
    }

    @Test
    void anAdminPostToTheFinanceAppIsRedirectedAndChangesNothing() throws Exception {
        mockMvc.perform(post("/transactions").with(user(admin)).with(csrf()).param("concept", "x"))
                .andExpect(status().isFound()).andExpect(redirectedUrl("/admin"));
        mockMvc.perform(post("/categories").with(user(admin)).with(csrf()).param("name", "Comida"))
                .andExpect(status().isFound()).andExpect(redirectedUrl("/admin"));

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM categories", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM transactions", Integer.class)).isZero();
    }

    @Test
    void anAdminKeepsTheAdminAreaAndTheLanguageSwitch() throws Exception {
        mockMvc.perform(get("/admin").with(user(admin))).andExpect(status().isOk());
        mockMvc.perform(get("/admin/users").with(user(admin))).andExpect(status().isOk());
        mockMvc.perform(post("/locale/it").with(user(admin)).with(csrf()).header("Referer", "http://localhost/settings"))
                .andExpect(status().isFound()).andExpect(redirectedUrl("/settings"));
    }

    @Test
    void aUserIsUnaffected() throws Exception {
        mockMvc.perform(get("/dashboard").with(user(ana))).andExpect(status().isOk());
        mockMvc.perform(get("/transactions").with(user(ana))).andExpect(status().isOk());
        mockMvc.perform(get("/").with(user(ana))).andExpect(status().isFound()).andExpect(redirectedUrl("/dashboard"));
        mockMvc.perform(get("/admin").with(user(ana))).andExpect(status().isNotFound());
    }

    @Test
    void anAnonymousVisitorIsUnaffected() throws Exception {
        mockMvc.perform(get("/")).andExpect(status().isOk());
        mockMvc.perform(get("/login")).andExpect(status().isOk());
        mockMvc.perform(get("/privacidad")).andExpect(status().isOk());
        mockMvc.perform(get("/dashboard")).andExpect(status().isFound())
                .andExpect(redirectedUrl("http://localhost/login"));
    }

    // ---- settings -------------------------------------------------------------------------

    @Test
    void anAdminSettingsPageKeepsThePasswordFormAndHidesTheFinanceSections() throws Exception {
        mockMvc.perform(get("/settings").with(user(admin)))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("action=\"/settings/password\"")))
                .andExpect(content().string(not(containsString("/settings/ai"))))
                .andExpect(content().string(not(containsString("Lectura de recibos con IA"))))
                .andExpect(content().string(not(containsString("/settings/currency"))))
                .andExpect(content().string(not(containsString("/settings/ingest-tokens"))));
    }

    @Test
    void aUserSettingsPageStillOffersTheReceiptReadingKey() throws Exception {
        mockMvc.perform(get("/settings").with(user(ana)))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("action=\"/settings/ai\"")))
                .andExpect(content().string(containsString("action=\"/settings/currency\"")))
                .andExpect(content().string(containsString("action=\"/settings/ingest-tokens\"")))
                .andExpect(content().string(containsString("action=\"/settings/password\"")));
    }

    @Test
    void anAdminCannotSaveOrRemoveAnAiKeyNorSetACurrency() throws Exception {
        mockMvc.perform(post("/settings/ai").with(user(admin)).with(csrf())
                        .param("provider", "OPENROUTER").param("apiKey", "sk-or-v1-0123456789abcdef"))
                .andExpect(status().isFound()).andExpect(redirectedUrl("/admin"));
        mockMvc.perform(post("/settings/ai/delete").with(user(admin)).with(csrf()))
                .andExpect(status().isFound()).andExpect(redirectedUrl("/admin"));
        mockMvc.perform(post("/settings/currency").with(user(admin)).with(csrf()).param("currency", "ARS"))
                .andExpect(status().isFound()).andExpect(redirectedUrl("/admin"));
        mockMvc.perform(post("/settings/ingest-tokens").with(user(admin)).with(csrf()).param("label", "phone"))
                .andExpect(status().isFound()).andExpect(redirectedUrl("/admin"));

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM user_ai_settings", Integer.class)).isZero();
    }

    @Test
    void anAdminCanStillSubmitThePasswordForm() throws Exception {
        // A wrong current password is answered by the settings page itself, not by the redirect to /admin.
        mockMvc.perform(post("/settings/password").with(user(admin)).with(csrf())
                        .param("currentPassword", "not-the-password")
                        .param("newPassword", "another-long-passphrase-1")
                        .param("confirmPassword", "another-long-passphrase-1"))
                .andExpect(status().is(not(302)));
    }

    // ---- chrome ---------------------------------------------------------------------------

    @ParameterizedTest
    @ValueSource(strings = {"/admin", "/admin/users", "/settings"})
    void anAdminSeesNoFinanceNavigationAndTheBrandPointsToTheAdminHome(String path) throws Exception {
        mockMvc.perform(get(path).with(user(admin)))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("<a class=\"brand\" href=\"/admin\"")))
                .andExpect(content().string(not(containsString("class=\"tabbar\""))))
                .andExpect(content().string(not(containsString("Navegación principal"))))
                .andExpect(content().string(not(containsString("href=\"/dashboard\""))))
                .andExpect(content().string(not(containsString("href=\"/transactions\""))))
                .andExpect(content().string(containsString("href=\"/settings\"")))
                .andExpect(content().string(containsString("action=\"/logout\"")))
                .andExpect(content().string(containsString("action=\"/locale/es\"")));
    }

    @Test
    void aUserKeepsTheTabBarAndTheDashboardBrand() throws Exception {
        mockMvc.perform(get("/dashboard").with(user(ana)))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("<a class=\"brand\" href=\"/dashboard\"")))
                .andExpect(content().string(containsString("class=\"tabbar\"")))
                .andExpect(content().string(containsString("Navegación principal")));
    }

    // ---- no finance seeding ---------------------------------------------------------------

    @Test
    void signingInGivesAnAdminNoCategoriesButStillSeedsAUser() throws Exception {
        mockMvc.perform(formLogin().user("email", ADMIN_EMAIL).password(PASSWORD)).andExpect(status().isFound());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM categories", Integer.class)).isZero();

        mockMvc.perform(formLogin().user("email", USER_EMAIL).password(PASSWORD)).andExpect(status().isFound());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM categories", Integer.class)).isPositive();
    }
}
