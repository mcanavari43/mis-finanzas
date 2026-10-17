package com.misfinanzas.expensetracker.integration;

import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.domain.CategoryBudget;
import com.misfinanzas.expensetracker.domain.Transaction;
import com.misfinanzas.expensetracker.domain.TransactionType;
import com.misfinanzas.expensetracker.extraction.ReceiptExtractionService;
import com.misfinanzas.expensetracker.repository.CategoryBudgetRepository;
import com.misfinanzas.expensetracker.repository.CategoryRepository;
import com.misfinanzas.expensetracker.repository.TransactionRepository;
import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.support.Owners;
import com.misfinanzas.expensetracker.support.PinnedClockConfig;
import com.misfinanzas.expensetracker.support.TestUsers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The bug this feature fixes, end to end: editing the budget "for November" on the Customize page must not
 * change October (or any earlier month) in the Customize page or in Insights.
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:BudgetByMonthIntegrationTest;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
@Transactional
@Import(PinnedClockConfig.class)
class BudgetByMonthIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private CategoryRepository categoryRepository;

    @Autowired
    private TransactionRepository transactionRepository;

    @Autowired
    private CategoryBudgetRepository budgetRepository;

    @MockitoBean
    private ReceiptExtractionService receiptExtractor;

    private long userId;
    private long ocioId;

    @BeforeEach
    void aBudgetThatPredatesVersioning() {
        userId = Owners.create(userRepository, "budget-months@example.com");
        Category ocio = categoryRepository.save(new Category(userId, "Ocio", "ocio"));
        ocioId = ocio.getId();
        transactionRepository.save(new Transaction(userId, TransactionType.EXPENSE, new BigDecimal("90.00"), "EUR",
                LocalDate.of(2026, 10, 5), "Cine", ocio));
        transactionRepository.save(new Transaction(userId, TransactionType.EXPENSE, new BigDecimal("90.00"), "EUR",
                LocalDate.of(2026, 11, 5), "Cine", ocio));
        budgetRepository.save(new CategoryBudget(userId, ocio, "EUR", CategoryBudget.FROM_THE_BEGINNING,
                new BigDecimal("100.00")));
    }

    private void save(String month, String limit) throws Exception {
        mockMvc.perform(post("/customize/budgets").with(csrf()).with(user(TestUsers.principal(userId)))
                        .param("currency", "EUR").param("month", month).param("limits[" + ocioId + "]", limit))
                .andExpect(redirectedUrl("/customize?month=" + month));
    }

    private String customize(String month) throws Exception {
        return mockMvc.perform(get("/customize").with(user(TestUsers.principal(userId))).param("month", month))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    private String insights(String period) throws Exception {
        return mockMvc.perform(get("/insights").with(user(TestUsers.principal(userId))).param("period", period))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    /** The prefilled value of a category's limit input, or null when the input is empty. */
    private static String limitInput(String html, long categoryId) {
        java.util.regex.Matcher tag = java.util.regex.Pattern
                .compile("<input[^>]*name=\"limits\\[" + categoryId + "\\]\"[^>]*>").matcher(html);
        assertThat(tag.find()).as("the input of category " + categoryId).isTrue();
        java.util.regex.Matcher value = java.util.regex.Pattern.compile("value=\"([^\"]*)\"").matcher(tag.group());
        return value.find() && !value.group(1).isEmpty() ? value.group(1) : null;
    }

    @Test
    void editingNovemberLeavesOctoberUnchangedAndDecemberInheritsNovember() throws Exception {
        save("2026-11", "200");

        assertThat(limitInput(customize("2026-10"), ocioId)).isEqualTo("100.00");
        assertThat(limitInput(customize("2026-11"), ocioId)).isEqualTo("200.00");
        assertThat(limitInput(customize("2026-12"), ocioId)).isEqualTo("200.00");
        assertThat(insights("2026-10")).contains("100,00").doesNotContain("200,00");
        assertThat(insights("2026-11")).contains("200,00");
        assertThat(insights("2026-12")).contains("200,00");
    }

    @Test
    void aBlankInNovemberRemovesTheBudgetFromNovemberOnAndOctoberKeepsIt() throws Exception {
        save("2026-11", "");

        assertThat(limitInput(customize("2026-10"), ocioId)).isEqualTo("100.00");
        assertThat(limitInput(customize("2026-11"), ocioId)).isNull();
        assertThat(limitInput(customize("2026-12"), ocioId)).isNull();
        assertThat(insights("2026-10")).contains("100,00");
        assertThat(insights("2026-11")).doesNotContain("budget-progress-list");
    }

    @Test
    void savingTheUntouchedFormWritesNothing() throws Exception {
        save("2026-11", "100.00");
        save("2026-12", "100");

        assertThat(budgetRepository.findAllOrdered(userId)).hasSize(1);
    }

    @Test
    void anInvalidMonthInTheAddressFallsBackToTheCurrentMonthInsteadOfFailing() throws Exception {
        assertThat(customize("not-a-month")).contains("octubre 2026");
        assertThat(customize("0000-00")).contains("octubre 2026");
    }
}
