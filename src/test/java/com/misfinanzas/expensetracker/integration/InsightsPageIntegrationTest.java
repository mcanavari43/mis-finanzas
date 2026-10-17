package com.misfinanzas.expensetracker.integration;

import org.junit.jupiter.api.BeforeEach;
import com.misfinanzas.expensetracker.support.Owners;
import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.support.TestUsers;
import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.domain.CategoryBudget;
import com.misfinanzas.expensetracker.domain.Transaction;
import com.misfinanzas.expensetracker.domain.TransactionType;
import com.misfinanzas.expensetracker.extraction.ReceiptExtractionService;
import com.misfinanzas.expensetracker.repository.CategoryBudgetRepository;
import com.misfinanzas.expensetracker.repository.CategoryRepository;
import com.misfinanzas.expensetracker.repository.TransactionRepository;
import com.misfinanzas.expensetracker.service.InsightsService.BudgetState;
import com.misfinanzas.expensetracker.service.InsightsService.Message;
import com.misfinanzas.expensetracker.web.Tone;
import com.misfinanzas.expensetracker.web.ToneCopy;
import org.springframework.context.MessageSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.Locale;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Renders the insights page end to end (templates, messages and grouped queries). */
@SpringBootTest(properties =
        "spring.datasource.url=jdbc:h2:mem:InsightsPageIntegrationTest;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
@Transactional
class InsightsPageIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private TransactionRepository transactionRepository;

    @Autowired
    private CategoryRepository categoryRepository;

    @Autowired
    private CategoryBudgetRepository budgetRepository;

    @MockitoBean
    private ReceiptExtractionService receiptExtractor;

    private void expense(LocalDate date, String amount, String concept, Category category) {
        transactionRepository.save(new Transaction(userId, TransactionType.EXPENSE, new BigDecimal(amount), "EUR", date,
                concept, category));
    }

    @Autowired
    private UserRepository userRepository;

    private long userId;

    @BeforeEach
    void createOwner() {
        userId = Owners.create(userRepository, "owner@example.com");
    }

    @Test
    void insightsPage_showsHighlightsCutBacksAndBudgetStatesWithTextLabels() throws Exception {
        Category restaurants = categoryRepository.save(new Category(userId, "Restaurantes", "restaurantes"));
        Category food = categoryRepository.save(new Category(userId, "Supermercado", "supermercado"));
        expense(LocalDate.of(2026, 5, 10), "100.00", "VIPS", restaurants);
        expense(LocalDate.of(2026, 6, 10), "180.00", "VIPS", restaurants);
        expense(LocalDate.of(2026, 6, 12), "450.00", "Mercadona", food);
        budgetRepository.save(new CategoryBudget(userId, food, "EUR", CategoryBudget.FROM_THE_BEGINNING,
                new BigDecimal("400.00")));
        budgetRepository.save(new CategoryBudget(userId, restaurants, "EUR", CategoryBudget.FROM_THE_BEGINNING,
                new BigDecimal("200.00")));

        Message aboveAverage = new Message(Message.ABOVE_AVERAGE, "Restaurantes", "Restaurantes", 80);
        Message overBudget = new Message(Message.OVER_BUDGET, "Supermercado", "Supermercado", 113,
                new BigDecimal("400.00"), "EUR", new BigDecimal("50.00"));

        mockMvc.perform(get("/insights").with(user(TestUsers.principal(userId))).param("period", "2026-06").param("currency", "EUR"))
                .andExpect(status().isOk())
                .andExpect(content().string(allOf(
                        containsString("Análisis del mes"),
                        containsString(html(normal(aboveAverage))),
                        containsString(html(normal(overBudget))),
                        containsString(html(toneCopy.page(Tone.NORMAL, JUNE, SPANISH)
                                .budgetLabel(BudgetState.OVER, "Supermercado"))),
                        containsString(html(toneCopy.page(Tone.NORMAL, JUNE, SPANISH)
                                .budgetLabel(BudgetState.WARNING, "Restaurantes"))),
                        containsString("aria-pressed=\"true\">&#x1F642;"),
                        containsString("data-percent=\"100\""),
                        containsString("data-percent=\"90\""))));

        // The normal-tone wording keeps the numbers.
        org.assertj.core.api.Assertions.assertThat(normal(aboveAverage)).contains("Restaurantes", "80%");
        org.assertj.core.api.Assertions.assertThat(normal(overBudget)).contains("Supermercado");

        mockMvc.perform(get("/dashboard").with(user(TestUsers.principal(userId))).param("period", "2026-06"))
                .andExpect(content().string(allOf(
                        containsString("href=\"/insights?period=2026-06&amp;currency=EUR\""),
                        containsString(html(normal(aboveAverage))))));
    }

    @Test
    void theManageLinkCarriesTheViewedMonthAndOnlyANonDefaultCurrency() throws Exception {
        mockMvc.perform(get("/insights").with(user(TestUsers.principal(userId))).param("period", "2026-06"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("href=\"/customize?month=2026-06\"")));

        Category travel = categoryRepository.save(new Category(userId, "Viajes", "viajes"));
        transactionRepository.save(new Transaction(userId, TransactionType.EXPENSE, new BigDecimal("30.00"), "USD",
                LocalDate.of(2026, 7, 3), "Hotel", travel));
        mockMvc.perform(get("/insights").with(user(TestUsers.principal(userId))).param("period", "2026-07")
                        .param("currency", "USD"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("href=\"/customize?month=2026-07&amp;currency=USD\"")));
    }

    @Test
    void budgetsShownForAMonthAreTheOnesInForceThen() throws Exception {
        Category food = categoryRepository.save(new Category(userId, "Supermercado", "supermercado"));
        expense(LocalDate.of(2026, 5, 10), "50.00", "Mercadona", food);
        expense(LocalDate.of(2026, 6, 10), "50.00", "Mercadona", food);
        budgetRepository.save(new CategoryBudget(userId, food, "EUR", CategoryBudget.FROM_THE_BEGINNING,
                new BigDecimal("100.00")));
        budgetRepository.save(new CategoryBudget(userId, food, "EUR", LocalDate.of(2026, 6, 1),
                new BigDecimal("500.00")));

        mockMvc.perform(get("/insights").with(user(TestUsers.principal(userId))).param("period", "2026-05"))
                .andExpect(content().string(allOf(containsString("100,00"), containsString("50%"))));
        mockMvc.perform(get("/insights").with(user(TestUsers.principal(userId))).param("period", "2026-06"))
                .andExpect(content().string(allOf(containsString("500,00"), containsString("10%"))));
    }

    @Test
    void angryTone_rendersTheAngryVariantOnInsightsAndDashboard() throws Exception {
        Category restaurants = categoryRepository.save(new Category(userId, "Restaurantes", "restaurantes"));
        expense(LocalDate.of(2026, 5, 10), "100.00", "VIPS", restaurants);
        expense(LocalDate.of(2026, 6, 10), "180.00", "VIPS", restaurants);
        Message aboveAverage = new Message(Message.ABOVE_AVERAGE, "Restaurantes", "Restaurantes", 80);
        // The only above-average item on the page, so it gets the page's first variant.
        String angryKey = ToneCopy.key(Message.ABOVE_AVERAGE, Tone.ANGRY,
                ToneCopy.variant(JUNE, Message.ABOVE_AVERAGE, Tone.ANGRY, 0));
        String angry = messageSource.getMessage(angryKey, aboveAverage.args(), SPANISH);

        org.assertj.core.api.Assertions.assertThat(angryKey).matches("insight\\.aboveAverage\\.angry\\.[1-8]");
        org.assertj.core.api.Assertions.assertThat(angry).isNotEqualTo(normal(aboveAverage)).contains("80%");

        // The signed-in user's tone comes from users.tone (the cookie only serves the demo and anonymous cases).
        userRepository.updateTone(userId, "angry");
        mockMvc.perform(get("/insights").with(user(TestUsers.principal(userId))).param("period", "2026-06").param("currency", "EUR"))
                .andExpect(status().isOk())
                .andExpect(content().string(allOf(
                        containsString(html(angry)),
                        containsString("aria-pressed=\"true\">&#x1F92C;"))));
        mockMvc.perform(get("/dashboard").with(user(TestUsers.principal(userId))).param("period", "2026-06"))
                .andExpect(content().string(containsString(html(angry))));
    }

    private static final YearMonth JUNE = YearMonth.of(2026, 6);
    private static final Locale SPANISH = Locale.forLanguageTag("es");

    @Autowired
    private ToneCopy toneCopy;

    @Autowired
    private MessageSource messageSource;

    private String normal(Message message) {
        return toneCopy.text(message, Tone.NORMAL, JUNE, SPANISH);
    }

    /** Thymeleaf's text escaping. */
    private static String html(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;");
    }

    @Test
    void largestExpenses_showTheCategoryName_whenTheDescriptionIsBlank() throws Exception {
        Category food = categoryRepository.save(new Category(userId, "Supermercado", "supermercado"));
        expense(LocalDate.of(2026, 6, 12), "450.00", "", food);

        mockMvc.perform(get("/insights").with(user(TestUsers.principal(userId))).param("period", "2026-06").param("currency", "EUR"))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.matchesRegex(
                        "(?s).*<span class=\"insight-name\">\\s*<span class=\"muted\">Supermercado</span>.*")));
    }

    @Test
    void insightsPage_rendersEmptyMonthWithoutErrors() throws Exception {
        mockMvc.perform(get("/insights").with(user(TestUsers.principal(userId))).param("period", "1999-01"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("No hay presupuestos en EUR.")));
    }
}
