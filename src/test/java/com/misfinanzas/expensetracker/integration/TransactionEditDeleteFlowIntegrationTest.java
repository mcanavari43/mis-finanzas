package com.misfinanzas.expensetracker.integration;

import org.junit.jupiter.api.BeforeEach;
import com.misfinanzas.expensetracker.support.Owners;
import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.support.TestUsers;
import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.domain.Transaction;
import com.misfinanzas.expensetracker.domain.TransactionType;
import com.misfinanzas.expensetracker.extraction.ReceiptExtractionService;
import com.misfinanzas.expensetracker.repository.CategoryRepository;
import com.misfinanzas.expensetracker.repository.TransactionRepository;
import com.misfinanzas.expensetracker.service.TransactionService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * End-to-end verification that editing and deleting a transaction (spec:
 * "Transaction Edit and Delete") recalculates the dashboard's period
 * income/expense totals and category breakdown through the real
 * {@code TransactionController -> TransactionService -> TransactionRepository}
 * stack.
 *
 * <p>Overrides the shared test datasource URL with a DB name unique to this
 * class, so isolation from other {@code @SpringBootTest} classes does not
 * depend on Surefire's default sequential class ordering.
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:TransactionEditDeleteFlowIntegrationTest;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
@Transactional
class TransactionEditDeleteFlowIntegrationTest {

    private static final LocalDate FROM = LocalDate.of(2026, 6, 1);
    private static final LocalDate TO = LocalDate.of(2026, 6, 30);

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private TransactionService transactionService;

    @Autowired
    private TransactionRepository transactionRepository;

    @Autowired
    private CategoryRepository categoryRepository;

    @MockitoBean
    private ReceiptExtractionService receiptExtractor;

    @Autowired
    private UserRepository userRepository;

    private long userId;

    @BeforeEach
    void createOwner() {
        userId = Owners.create(userRepository, "owner@example.com");
    }

    @Test
    void editingExpense_recalculatesExpenseTotalAndCategoryBreakdown() throws Exception {
        Category groceries = categoryRepository.save(new Category(userId, "Supermercado", "supermercado"));
        Transaction expense = transactionRepository.save(new Transaction(userId, TransactionType.EXPENSE,
                new BigDecimal("50.00"), "EUR", LocalDate.of(2026, 6, 10), "Mercadona", groceries));

        assertThat(transactionService.expenseTotal(userId, FROM, TO, "EUR")).isEqualByComparingTo("50.00");

        mockMvc.perform(post("/transactions/" + expense.getId()).with(csrf()).with(user(TestUsers.principal(userId)))
                        .param("type", "EXPENSE")
                        .param("amount", "80.00")
                        .param("currency", "EUR")
                        .param("date", "2026-06-10")
                        .param("concept", "Mercadona (corrected)")
                        .param("newCategory", "Supermercado"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/transactions"));

        assertThat(transactionService.expenseTotal(userId, FROM, TO, "EUR")).isEqualByComparingTo("80.00");
        List<TransactionService.CategoryBreakdown> breakdown = transactionService.categoryBreakdown(userId, FROM, TO, "EUR");
        assertThat(breakdown).hasSize(1);
        assertThat(breakdown.get(0).categoryName()).isEqualTo("Supermercado");
        assertThat(breakdown.get(0).amount()).isEqualByComparingTo("80.00");
        assertThat(breakdown.get(0).percentage()).isEqualByComparingTo("100.00");

        Transaction reloaded = transactionRepository.findByIdAndUserId(expense.getId(), userId).orElseThrow();
        assertThat(reloaded.getConcept()).isEqualTo("Mercadona (corrected)");
    }

    @Test
    void deletingExpense_removesItFromLedgerAndRecalculatesTotalsAndBreakdown() throws Exception {
        Category groceries = categoryRepository.save(new Category(userId, "Supermercado", "supermercado"));
        Category transport = categoryRepository.save(new Category(userId, "Transporte", "transporte"));
        Transaction groceriesExpense = transactionRepository.save(new Transaction(userId, TransactionType.EXPENSE,
                new BigDecimal("60.00"), "EUR", LocalDate.of(2026, 6, 5), "Mercadona", groceries));
        transactionRepository.save(new Transaction(userId, TransactionType.EXPENSE,
                new BigDecimal("40.00"), "EUR", LocalDate.of(2026, 6, 6), "Bus pass", transport));

        assertThat(transactionService.expenseTotal(userId, FROM, TO, "EUR")).isEqualByComparingTo("100.00");

        mockMvc.perform(post("/transactions/" + groceriesExpense.getId() + "/delete").with(csrf()).with(user(TestUsers.principal(userId))))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/transactions"));

        assertThat(transactionRepository.findByIdAndUserId(groceriesExpense.getId(), userId)).isEmpty();
        assertThat(transactionService.expenseTotal(userId, FROM, TO, "EUR")).isEqualByComparingTo("40.00");

        List<TransactionService.CategoryBreakdown> breakdown = transactionService.categoryBreakdown(userId, FROM, TO, "EUR");
        assertThat(breakdown).hasSize(1);
        assertThat(breakdown.get(0).categoryName()).isEqualTo("Transporte");
        assertThat(breakdown.get(0).percentage()).isEqualByComparingTo("100.00");
    }

    @Test
    void editingIncome_recalculatesIncomeTotal_withoutAffectingCategoryBreakdown() throws Exception {
        Transaction income = transactionRepository.save(new Transaction(userId, TransactionType.INCOME,
                new BigDecimal("1500.00"), "EUR", LocalDate.of(2026, 6, 1), "Salary", null));

        assertThat(transactionService.incomeTotal(userId, FROM, TO, "EUR")).isEqualByComparingTo("1500.00");

        mockMvc.perform(post("/transactions/" + income.getId()).with(csrf()).with(user(TestUsers.principal(userId)))
                        .param("type", "INCOME")
                        .param("amount", "1600.00")
                        .param("currency", "EUR")
                        .param("date", "2026-06-01")
                        .param("concept", "Salary (raise)"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/transactions"));

        assertThat(transactionService.incomeTotal(userId, FROM, TO, "EUR")).isEqualByComparingTo("1600.00");
        assertThat(transactionService.categoryBreakdown(userId, FROM, TO, "EUR")).isEmpty();
    }

    @Test
    void anotherUsersTransaction_isNotFoundOnEditFormUpdateAndDelete_andStaysUnchanged() throws Exception {
        long intruder = Owners.create(userRepository, "intruder@example.com");
        Category groceries = categoryRepository.save(new Category(userId, "Supermercado", "supermercado"));
        Transaction mine = transactionRepository.save(new Transaction(userId, TransactionType.EXPENSE,
                new BigDecimal("50.00"), "EUR", LocalDate.of(2026, 6, 10), "Mercadona", groceries));

        mockMvc.perform(get("/transactions/" + mine.getId() + "/edit").with(user(TestUsers.principal(intruder))))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/transactions/" + mine.getId()).with(csrf()).with(user(TestUsers.principal(intruder)))
                        .param("type", "EXPENSE").param("amount", "1.00").param("currency", "EUR")
                        .param("date", "2026-06-10").param("concept", "Hijacked").param("newCategory", "Supermercado"))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/transactions/" + mine.getId() + "/delete").with(csrf())
                        .with(user(TestUsers.principal(intruder))))
                .andExpect(status().isNotFound());

        Transaction unchanged = transactionRepository.findByIdAndUserId(mine.getId(), userId).orElseThrow();
        assertThat(unchanged.getConcept()).isEqualTo("Mercadona");
        assertThat(unchanged.getAmount()).isEqualByComparingTo("50.00");
        assertThat(categoryRepository.findByUserIdOrderByDisplayNameAsc(intruder)).isEmpty();
        assertThat(transactionService.expenseTotal(intruder, FROM, TO, "EUR")).isEqualByComparingTo("0");
    }
}
