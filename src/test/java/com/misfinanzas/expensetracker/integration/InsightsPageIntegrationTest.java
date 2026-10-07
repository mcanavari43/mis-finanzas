package com.misfinanzas.expensetracker.integration;

import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.domain.CategoryBudget;
import com.misfinanzas.expensetracker.domain.Transaction;
import com.misfinanzas.expensetracker.domain.TransactionType;
import com.misfinanzas.expensetracker.extraction.ReceiptExtractor;
import com.misfinanzas.expensetracker.repository.CategoryBudgetRepository;
import com.misfinanzas.expensetracker.repository.CategoryRepository;
import com.misfinanzas.expensetracker.repository.TransactionRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;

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

    @MockBean
    private ReceiptExtractor receiptExtractor;

    private void expense(LocalDate date, String amount, String concept, Category category) {
        transactionRepository.save(new Transaction(TransactionType.EXPENSE, new BigDecimal(amount), "EUR", date,
                concept, category));
    }

    @Test
    void insightsPage_showsHighlightsCutBacksAndBudgetStatesWithTextLabels() throws Exception {
        Category restaurants = categoryRepository.save(new Category("Restaurantes", "restaurantes"));
        Category food = categoryRepository.save(new Category("Supermercado", "supermercado"));
        expense(LocalDate.of(2026, 5, 10), "100.00", "VIPS", restaurants);
        expense(LocalDate.of(2026, 6, 10), "180.00", "VIPS", restaurants);
        expense(LocalDate.of(2026, 6, 12), "450.00", "Mercadona", food);
        budgetRepository.save(new CategoryBudget(food, "EUR", new BigDecimal("400.00")));
        budgetRepository.save(new CategoryBudget(restaurants, "EUR", new BigDecimal("200.00")));

        mockMvc.perform(get("/insights").param("period", "2026-06").param("currency", "EUR"))
                .andExpect(status().isOk())
                .andExpect(content().string(allOf(
                        containsString("Análisis del mes"),
                        containsString("Restaurantes: 80% por encima de tu media de 6 meses"),
                        containsString("Supermercado: 113% de su presupuesto de 400,00 EUR"),
                        containsString("Superado"),
                        containsString("Cerca del límite"),
                        containsString("data-percent=\"100\""),
                        containsString("data-percent=\"90\""))));

        mockMvc.perform(get("/dashboard").param("period", "2026-06"))
                .andExpect(content().string(containsString("href=\"/insights?period=2026-06&amp;currency=EUR\"")));
    }

    @Test
    void insightsPage_rendersEmptyMonthWithoutErrors() throws Exception {
        mockMvc.perform(get("/insights").param("period", "1999-01"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("No hay presupuestos en EUR.")));
    }
}
