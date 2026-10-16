package com.misfinanzas.expensetracker.demo;

import com.misfinanzas.expensetracker.domain.Transaction;
import com.misfinanzas.expensetracker.domain.TransactionType;
import com.misfinanzas.expensetracker.extraction.ManualOnlyReceiptExtractionService;
import com.misfinanzas.expensetracker.extraction.ReceiptExtractionService;
import com.misfinanzas.expensetracker.repository.CategoryBudgetRepository;
import com.misfinanzas.expensetracker.repository.CategoryRepository;
import com.misfinanzas.expensetracker.repository.TransactionRepository;
import com.misfinanzas.expensetracker.service.BudgetService;
import com.misfinanzas.expensetracker.service.TransactionService;
import com.misfinanzas.expensetracker.support.PinnedClockConfig;
import com.misfinanzas.expensetracker.config.UserBootstrap;
import com.misfinanzas.expensetracker.domain.User;
import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.security.CurrentUserId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.transaction.PlatformTransactionManager;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import com.misfinanzas.expensetracker.web.Tone;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The public demo: extraction is off (manual entry only, no cipher or keys), every
 * page shows the "nothing is kept" banner, the nightly reset restores a fresh
 * year, and it works behind a TLS-terminating proxy.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:DemoProfileIntegrationTest;DB_CLOSE_DELAY=-1",
        "app.repo-url=https://github.com/example/mis-finanzas",
        "management.endpoints.web.exposure.include=health",
        "management.endpoint.health.show-details=never",
        "management.endpoint.health.show-components=never"})
@ActiveProfiles("demo")
@Import({PinnedClockConfig.class, DemoProfileIntegrationTest.WhoAmI.class})
@AutoConfigureMockMvc
@DirtiesContext
class DemoProfileIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private org.springframework.context.ApplicationContext applicationContext;

    @Autowired
    private ReceiptExtractionService receiptExtractor;

    @Autowired
    private DemoResetJob resetJob;

    @Autowired
    private TransactionService transactionService;

    @Autowired
    private TransactionRepository transactionRepository;

    @Autowired
    private CategoryRepository categoryRepository;

    @Autowired
    private CategoryBudgetRepository budgetRepository;

    @Autowired
    private BudgetService budgetService;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Test
    void theBareDomainStillOpensTheDashboard_noLandingPageInTheDemo() throws Exception {
        mockMvc.perform(get("/"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/dashboard"));
    }

    @Test
    void extractionIsDisabled_andTheUiOffersManualEntry() throws Exception {
        assertThat(receiptExtractor).isInstanceOf(ManualOnlyReceiptExtractionService.class);
        assertThat(receiptExtractor.isDisabled()).isTrue();

        mockMvc.perform(get("/dashboard"))
                .andExpect(status().isOk())
                .andExpect(content().string(allOf(
                        containsString("class=\"demo-banner\""),
                        containsString("NO se guarda"),
                        containsString("href=\"https://github.com/example/mis-finanzas\""),
                        containsString("Añadir"),
                        not(containsString("href=\"/upload\"")))));

        mockMvc.perform(get("/upload"))
                .andExpect(status().isOk())
                .andExpect(content().string(allOf(
                        containsString("la lectura automática de recibos está desactivada"),
                        not(containsString("data-loading-form")))));

        MockMultipartFile photo = new MockMultipartFile("photo", "r.jpg", "image/jpeg", "x".getBytes());
        mockMvc.perform(multipart("/upload").file(photo).with(csrf()))
                .andExpect(redirectedUrl("/transactions/new?type=EXPENSE"));
    }

    @Test
    void nightlyReset_discardsVisitorDataAndRestoresTheSeed() {
        long demoId = userRepository.findByEmail(UserBootstrap.DEMO_EMAIL).orElseThrow().getId();
        long seeded = transactionRepository.countByUserId(demoId);
        transactionService.save(demoId, TransactionType.EXPENSE, new com.misfinanzas.expensetracker.service.TransactionCommand(
                new BigDecimal("9999.00"), "EUR", PinnedClockConfig.TODAY, "Visitor test", "Visitor category"));
        assertThat(transactionRepository.countByUserId(demoId)).isEqualTo(seeded + 1);

        resetJob.resetDemoData();

        assertThat(transactionRepository.countByUserId(demoId)).isEqualTo(seeded);
        assertThat(allDemoTransactions(demoId)).extracting(Transaction::getConcept).doesNotContain("Visitor test");
        assertThat(categoryRepository.findByUserIdAndNormalizedKey(demoId, "visitor category")).isEmpty();
        assertThat(budgetRepository.findAllOrdered(demoId)).hasSize(DemoDataSeeder.BUDGETS.size());
    }

    @Test
    void reseed_alwaysCoversTheTwelveMonthsEndingOnTheClocksToday() {
        LocalDate later = LocalDate.of(2027, 3, 15);
        DemoDataSeeder seederLater = new DemoDataSeeder(transactionService, transactionRepository, budgetService,
                categoryRepository, budgetRepository, userRepository, transactionManager,
                PinnedClockConfig.clockAt(later));

        seederLater.reseed();

        long demoId = userRepository.findByEmail(UserBootstrap.DEMO_EMAIL).orElseThrow().getId();
        Set<YearMonth> months = allDemoTransactions(demoId).stream()
                .map(tx -> YearMonth.from(tx.getDate())).collect(Collectors.toSet());
        assertThat(months).hasSize(DemoDataSeeder.MONTHS)
                .contains(YearMonth.of(2027, 3), YearMonth.of(2026, 4))
                .doesNotContain(YearMonth.of(2026, 3));
        assertThat(allDemoTransactions(demoId)).allMatch(tx -> !tx.getDate().isAfter(later));

        resetJob.resetDemoData(); // back to the pinned clock for the other tests
    }

    @Test
    void writesStillRequireACsrfToken() throws Exception {
        mockMvc.perform(post("/customize/budgets").with(csrf()).param("currency", "EUR")
                        .param("limits[999999]", "5.00"))
                .andExpect(status().isNotFound()); // past CSRF: the category simply does not exist

        mockMvc.perform(post("/customize/budgets").param("currency", "EUR").param("limits[999999]", "5.00"))
                .andExpect(status().isForbidden());
    }

    /** Test-only probe: reports who the security context says is calling. */
    @TestConfiguration
    static class WhoAmI {
        @RestController
        static class Probe {
            @GetMapping("/__test/whoami")
            String whoami(@CurrentUserId long userId) {
                Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
                return authentication.getName() + "|" + userId + "|" + authentication.getAuthorities();
            }
        }
    }

    @Autowired
    private UserRepository userRepository;

    private List<Transaction> allDemoTransactions(long demoId) {
        return transactionRepository.findByUserIdAndDateBetweenOrderByDateDescIdDesc(demoId,
                LocalDate.of(2000, 1, 1), LocalDate.of(2100, 1, 1));
    }

    @Test
    void theLanguageSwitchWorksButLeavesTheSharedDemoCategoriesAlone() throws Exception {
        long demoId = userRepository.findByEmail(UserBootstrap.DEMO_EMAIL).orElseThrow().getId();
        assertThat(applicationContext.getBeansOfType(
                com.misfinanzas.expensetracker.security.DefaultCategoriesOnLanguageSwitch.class)).isEmpty();
        assertThat(categoryRepository.findByUserIdAndNormalizedKey(demoId, "supermercado")).isPresent();

        mockMvc.perform(get("/dashboard"))
                .andExpect(content().string(containsString("action=\"/locale/it\"")));
        mockMvc.perform(post("/locale/it").with(csrf()).header("Referer", "http://localhost/dashboard"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/dashboard"))
                .andExpect(header().string("Set-Cookie", containsString("lang=it")));

        assertThat(categoryRepository.findByUserIdAndNormalizedKey(demoId, "supermercado")).isPresent();
        assertThat(categoryRepository.findByUserIdAndNormalizedKey(demoId, "spesa")).isEmpty();
    }

    @Test
    void theToneStaysInTheVisitorsCookie_becauseEveryVisitorSharesTheDemoUser() throws Exception {
        mockMvc.perform(post("/tone").with(csrf()).param("tone", "angry").param("returnTo", "/insights"))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string("Set-Cookie", containsString("tone=angry")));

        // A visitor without the cookie is not affected by the other visitor's choice.
        mockMvc.perform(get("/dashboard"))
                .andExpect(status().isOk())
                .andExpect(model().attribute("tone", Tone.NORMAL));
        mockMvc.perform(get("/dashboard").cookie(new jakarta.servlet.http.Cookie("tone", "passive")))
                .andExpect(model().attribute("tone", Tone.PASSIVE));
    }

    @Test
    void theAutoLoggedInVisitorSeesTheSeededDemoDataOfTheDemoUser() throws Exception {
        mockMvc.perform(get("/transactions").param("period", PinnedClockConfig.CURRENT_MONTH.toString()))
                .andExpect(status().isOk())
                .andExpect(content().string(allOf(containsString("Alquiler piso"), containsString("Endesa luz"))));
        mockMvc.perform(get("/customize"))
                .andExpect(status().isOk())
                .andExpect(content().string(allOf(containsString("Restaurantes"), containsString("Supermercado"))));
        mockMvc.perform(get("/dashboard"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Supermercado")));
    }

    @Test
    void everyVisitorIsSignedInAsTheSeededDemoUserWithoutLoggingIn() throws Exception {
        User demoUser = userRepository.findByEmail(UserBootstrap.DEMO_EMAIL).orElseThrow();

        mockMvc.perform(get("/__test/whoami"))
                .andExpect(status().isOk())
                .andExpect(content().string(UserBootstrap.DEMO_EMAIL + "|" + demoUser.getId() + "|[ROLE_USER]"));
        mockMvc.perform(get("/")).andExpect(status().is3xxRedirection());
        mockMvc.perform(get("/dashboard")).andExpect(status().isOk());
    }

    @Test
    void thePrivacyNoticeIsServedInTheDemoToo() throws Exception {
        mockMvc.perform(get("/privacidad")).andExpect(status().isOk());
    }

    @ParameterizedTest
    @ValueSource(strings = {"/login", "/register", "/admin", "/admin/users", "/settings", "/settings/password",
            "/reset", "/categories"})
    void theAccountRoutesDoNotExistInTheDemo(String path) throws Exception {
        mockMvc.perform(get(path)).andExpect(status().isNotFound());
    }

    @Test
    void categoryManagementIsHiddenInTheDemo() throws Exception {
        for (String path : new String[] {"/categories", "/categories/1/rename", "/categories/1/merge",
                "/categories/1/delete"}) {
            mockMvc.perform(post(path).with(csrf()).param("name", "x").param("targetId", "2"))
                    .andExpect(status().isNotFound());
        }
        // Customize still edits the budgets in the demo, without the category forms that would 404.
        mockMvc.perform(get("/customize"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("action=\"/customize/budgets\"")))
                .andExpect(content().string(org.hamcrest.Matchers.not(containsString("action=\"/categories"))));
        mockMvc.perform(get("/budgets"))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", "/customize"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/settings/ai", "/settings/ai/delete"})
    void theAiSettingsWritesDoNotExistInTheDemo(String path) throws Exception {
        mockMvc.perform(post(path).with(csrf()).param("provider", "GEMINI").param("apiKey", "abcdefgh12345678"))
                .andExpect(status().isNotFound());
    }

    @Test
    void registrationDoesNotExistInTheDemoEvenWithAToken() throws Exception {
        mockMvc.perform(get("/register").param("token", "anything")).andExpect(status().isNotFound());
        mockMvc.perform(post("/register").with(csrf()).param("token", "anything").param("email", "ana@example.com")
                        .param("password", "correct-horse-battery").param("confirmPassword", "correct-horse-battery"))
                .andExpect(status().isNotFound());
    }

    /** The demo has no landing page, so the "Quiero usarla" form and its storage do not exist there. */
    @Test
    void theContactFormDoesNotExistInTheDemo() throws Exception {
        mockMvc.perform(get("/contacto")).andExpect(status().isNotFound());
        mockMvc.perform(post("/contacto").with(csrf()).param("name", "Ana").param("contact", "x")
                .param("currentMethods", "NONE").param("wish", "y")).andExpect(status().isNotFound());
        assertThat(applicationContext.getBeanNamesForType(
                com.misfinanzas.expensetracker.service.ContactRequestService.class)).isEmpty();
    }

    @Test
    void theDemoHasNoTokenOrRegistrationBeans() {
        assertThat(applicationContext.getBeanNamesForType(
                com.misfinanzas.expensetracker.service.AccountTokenService.class)).isEmpty();
        assertThat(applicationContext.getBeanNamesForType(
                com.misfinanzas.expensetracker.service.RegistrationService.class)).isEmpty();
        assertThat(applicationContext.getBeanNamesForType(
                com.misfinanzas.expensetracker.web.RegistrationController.class)).isEmpty();
    }

    @Test
    void passwordResetAndChangeDoNotExistInTheDemoEvenWithAToken() throws Exception {
        mockMvc.perform(get("/reset").param("token", "anything")).andExpect(status().isNotFound());
        mockMvc.perform(post("/reset").with(csrf()).param("token", "anything").param("password", "correct-horse-battery")
                        .param("confirmPassword", "correct-horse-battery"))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/settings/password").with(csrf()).param("currentPassword", "x")
                        .param("newPassword", "correct-horse-battery").param("confirmPassword", "correct-horse-battery"))
                .andExpect(status().isNotFound());
    }

    @Test
    void theDemoHasNoPasswordServicesOrControllers() {
        assertThat(applicationContext.getBeanNamesForType(
                com.misfinanzas.expensetracker.service.PasswordChangeService.class)).isEmpty();
        assertThat(applicationContext.getBeanNamesForType(
                com.misfinanzas.expensetracker.service.PasswordResetService.class)).isEmpty();
        assertThat(applicationContext.getBeanNamesForType(
                com.misfinanzas.expensetracker.web.PasswordResetController.class)).isEmpty();
    }

    @Test
    void theDemoHasNoCipherBeanAndNeedsNoMasterKey() {
        assertThat(applicationContext.getBeanNamesForType(com.misfinanzas.expensetracker.security.SecretCipher.class))
                .isEmpty();
        assertThat(applicationContext.getBeanNamesForType(
                com.misfinanzas.expensetracker.service.AiSettingsService.class)).isEmpty();
    }

    @Test
    void thereIsNoLogoutFormInTheDemo() throws Exception {
        mockMvc.perform(get("/dashboard"))
                .andExpect(status().isOk())
                .andExpect(content().string(not(containsString("action=\"/logout\""))))
                .andExpect(content().string(not(containsString("logout-form"))));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/admin/users/enable", "/admin/users/disable", "/admin/users/reset", "/admin/resets/revoke", "/admin/resets/regenerate",
            "/admin/invitations", "/admin/invitations/revoke", "/admin/invitations/regenerate"})
    void theAdminWritesDoNotExistInTheDemo(String path) throws Exception {
        mockMvc.perform(post(path).with(csrf()).param("id", "1")).andExpect(status().isNotFound());
    }

    @Test
    void theDemoHasNoAdminBeansAndNoAdminLink() throws Exception {
        assertThat(applicationContext.getBeanNamesForType(
                com.misfinanzas.expensetracker.admin.AdminAccountService.class)).isEmpty();
        assertThat(applicationContext.getBeanNamesForType(
                com.misfinanzas.expensetracker.admin.AdminUserController.class)).isEmpty();
        assertThat(applicationContext.getBeanNamesForType(
                com.misfinanzas.expensetracker.admin.AdminInvitationController.class)).isEmpty();
        mockMvc.perform(get("/dashboard"))
                .andExpect(status().isOk())
                .andExpect(content().string(not(containsString("href=\"/admin\""))));
    }

    /** Same values as the production chain (SecurityIT): nginx no longer adds any of them. */
    private static final String EXPECTED_CSP = "default-src 'self'; script-src 'self'; style-src 'self'; "
            + "img-src 'self'; font-src 'self'; connect-src 'self'; manifest-src 'self'; object-src 'none'; "
            + "base-uri 'self'; form-action 'self'; frame-ancestors 'none'";

    @ParameterizedTest
    @ValueSource(strings = {"/dashboard", "/css/app.css", "/js/app.js", "/manifest.webmanifest", "/icons/icon.svg"})
    void pagesAndStaticAssetsBehindTheTlsProxyCarryEachSecurityHeaderExactlyOnce(String path) throws Exception {
        mockMvc.perform(get(path).header("X-Forwarded-Proto", "https"))
                .andExpect(status().isOk())
                .andExpect(header().stringValues("Strict-Transport-Security", "max-age=31536000"))
                .andExpect(header().stringValues("X-Content-Type-Options", "nosniff"))
                .andExpect(header().stringValues("X-Frame-Options", "DENY"))
                .andExpect(header().stringValues("Referrer-Policy", "same-origin"))
                .andExpect(header().stringValues("Content-Security-Policy", EXPECTED_CSP));
    }

    @Test
    void hstsIsSentOnSecureRequestsOnly() throws Exception {
        mockMvc.perform(get("/dashboard").secure(true))
                .andExpect(header().stringValues("Strict-Transport-Security", "max-age=31536000"));
        mockMvc.perform(get("/dashboard"))
                .andExpect(header().doesNotExist("Strict-Transport-Security"))
                .andExpect(header().stringValues("Content-Security-Policy", EXPECTED_CSP));
    }

    @Test
    void healthIsTheOnlyExposedEndpoint_withoutDetails() throws Exception {
        mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(content().json("{\"status\":\"UP\"}", JsonCompareMode.STRICT));
        mockMvc.perform(get("/actuator/env")).andExpect(status().isNotFound());
        mockMvc.perform(get("/actuator/beans")).andExpect(status().isNotFound());
    }
}
