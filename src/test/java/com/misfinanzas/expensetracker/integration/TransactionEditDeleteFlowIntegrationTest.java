package com.misfinanzas.expensetracker.integration;

import com.misfinanzas.expensetracker.support.TestUsers;
import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.domain.Transaction;
import com.misfinanzas.expensetracker.domain.TransactionType;
import com.misfinanzas.expensetracker.extraction.ReceiptExtractor;
import com.misfinanzas.expensetracker.repository.CategoryRepository;
import com.misfinanzas.expensetracker.repository.TransactionRepository;
import com.misfinanzas.expensetracker.service.TransactionService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.assertj.core.api.Assertions.assertThat;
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

    @MockBean
    private ReceiptExtractor receiptExtractor;

    @Test
    void editingExpense_recalculatesExpenseTotalAndCategoryBreakdown() throws Exception {
        Category groceries = categoryRepository.save(new Category("Supermercado", "supermercado"));
        Transaction expense = transactionRepository.save(new Transaction(TransactionType.EXPENSE,
                new BigDecimal("50.00"), "EUR", LocalDate.of(2026, 6, 10), "Mercadona", groceries));

        assertThat(transactionService.expenseTotal(FROM, TO, "EUR")).isEqualByComparingTo("50.00");

        mockMvc.perform(post("/transactions/" + expense.getId()).with(csrf()).with(user(TestUsers.principal(1)))
                        .param("type", "EXPENSE")
                        .param("amount", "80.00")
                        .param("currency", "EUR")
                        .param("date", "2026-06-10")
                        .param("concept", "Mercadona (corrected)")
                        .param("category", "Supermercado"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/transactions"));

        assertThat(transactionService.expenseTotal(FROM, TO, "EUR")).isEqualByComparingTo("80.00");
        List<TransactionService.CategoryBreakdown> breakdown = transactionService.categoryBreakdown(FROM, TO, "EUR");
        assertThat(breakdown).hasSize(1);
        assertThat(breakdown.get(0).categoryName()).isEqualTo("Supermercado");
        assertThat(breakdown.get(0).amount()).isEqualByComparingTo("80.00");
        assertThat(breakdown.get(0).percentage()).isEqualByComparingTo("100.00");

        Transaction reloaded = transactionRepository.findById(expense.getId()).orElseThrow();
        assertThat(reloaded.getConcept()).isEqualTo("Mercadona (corrected)");
    }

    @Test
    void deletingExpense_removesItFromLedgerAndRecalculatesTotalsAndBreakdown() throws Exception {
        Category groceries = categoryRepository.save(new Category("Supermercado", "supermercado"));
        Category transport = categoryRepository.save(new Category("Transporte", "transporte"));
        Transaction groceriesExpense = transactionRepository.save(new Transaction(TransactionType.EXPENSE,
                new BigDecimal("60.00"), "EUR", LocalDate.of(2026, 6, 5), "Mercadona", groceries));
        transactionRepository.save(new Transaction(TransactionType.EXPENSE,
                new BigDecimal("40.00"), "EUR", LocalDate.of(2026, 6, 6), "Bus pass", transport));

        assertThat(transactionService.expenseTotal(FROM, TO, "EUR")).isEqualByComparingTo("100.00");

        mockMvc.perform(post("/transactions/" + groceriesExpense.getId() + "/delete").with(csrf()).with(user(TestUsers.principal(1))))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/transactions"));

        assertThat(transactionRepository.findById(groceriesExpense.getId())).isEmpty();
        assertThat(transactionService.expenseTotal(FROM, TO, "EUR")).isEqualByComparingTo("40.00");

        List<TransactionService.CategoryBreakdown> breakdown = transactionService.categoryBreakdown(FROM, TO, "EUR");
        assertThat(breakdown).hasSize(1);
        assertThat(breakdown.get(0).categoryName()).isEqualTo("Transporte");
        assertThat(breakdown.get(0).percentage()).isEqualByComparingTo("100.00");
    }

    @Test
    void editingIncome_recalculatesIncomeTotal_withoutAffectingCategoryBreakdown() throws Exception {
        Transaction income = transactionRepository.save(new Transaction(TransactionType.INCOME,
                new BigDecimal("1500.00"), "EUR", LocalDate.of(2026, 6, 1), "Salary", null));

        assertThat(transactionService.incomeTotal(FROM, TO, "EUR")).isEqualByComparingTo("1500.00");

        mockMvc.perform(post("/transactions/" + income.getId()).with(csrf()).with(user(TestUsers.principal(1)))
                        .param("type", "INCOME")
                        .param("amount", "1600.00")
                        .param("currency", "EUR")
                        .param("date", "2026-06-01")
                        .param("concept", "Salary (raise)"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/transactions"));

        assertThat(transactionService.incomeTotal(FROM, TO, "EUR")).isEqualByComparingTo("1600.00");
        assertThat(transactionService.categoryBreakdown(FROM, TO, "EUR")).isEmpty();
    }
}
