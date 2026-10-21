package com.misfinanzas.expensetracker.integration;

import com.misfinanzas.expensetracker.domain.TransactionType;
import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.domain.Transaction;
import com.misfinanzas.expensetracker.extraction.ReceiptExtractionService;
import com.misfinanzas.expensetracker.repository.CategoryRepository;
import com.misfinanzas.expensetracker.repository.TransactionRepository;
import com.misfinanzas.expensetracker.repository.TransactionSeriesRepository;
import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.service.TransactionService;
import com.misfinanzas.expensetracker.support.Owners;
import com.misfinanzas.expensetracker.support.TestUsers;
import org.junit.jupiter.api.BeforeEach;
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * An expense paid in installments through the real controller, service and database: created as one series of
 * monthly expenses that add up to the total, shown with their position, counted in each month's totals, and
 * deleted alone or with the following ones; the series goes with its last installment. Another user can neither
 * see nor delete them.
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:InstallmentsFlowIntegrationTest;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
@Transactional
class InstallmentsFlowIntegrationTest {

    private static final LocalDate YEAR_START = LocalDate.of(2026, 1, 1);
    private static final LocalDate NEXT_YEAR_END = LocalDate.of(2027, 12, 31);

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private TransactionService transactionService;

    @Autowired
    private TransactionRepository transactionRepository;

    @Autowired
    private TransactionSeriesRepository seriesRepository;

    @Autowired
    private CategoryRepository categoryRepository;

    @Autowired
    private UserRepository userRepository;

    @MockitoBean
    private ReceiptExtractionService receiptExtractor;

    private long userId;
    private long otherId;
    private Category home;

    @BeforeEach
    void twoUsers() {
        userId = Owners.create(userRepository, "owner@example.com");
        otherId = Owners.create(userRepository, "other@example.com");
        home = categoryRepository.save(new Category(userId, "Hogar", "hogar"));
    }

    private List<Transaction> installments() {
        return transactionRepository.findByUserIdAndDateBetweenOrderByDateDescIdDesc(userId, YEAR_START,
                NEXT_YEAR_END).reversed();
    }

    private void buyTvInThreeInstallments() throws Exception {
        mockMvc.perform(post("/transactions").with(csrf()).with(user(TestUsers.principal(userId)))
                        .param("type", "EXPENSE").param("amount", "100.00").param("currency", "EUR")
                        .param("date", "2026-01-31").param("concept", "TV").param("categoryId", home.getId().toString())
                        .param("installments", "true").param("installmentCount", "3").param("installmentStart", ""))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/transactions?period=2026-01"));
    }

    @Test
    void anExpenseInInstallmentsBecomesOneExpensePerMonth_thatAddUpToTheTotal() throws Exception {
        buyTvInThreeInstallments();

        List<Transaction> rows = installments();
        assertThat(rows).extracting(Transaction::getDate).containsExactly(LocalDate.of(2026, 1, 31),
                LocalDate.of(2026, 2, 28), LocalDate.of(2026, 3, 31));
        assertThat(rows).extracting(Transaction::getAmount).containsExactly(new BigDecimal("33.33"),
                new BigDecimal("33.33"), new BigDecimal("33.34"));
        assertThat(rows).extracting(Transaction::getConcept).containsOnly("TV");
        assertThat(rows).extracting(Transaction::getInstallmentNumber).containsExactly(1, 2, 3);
        assertThat(rows).extracting(tx -> tx.getSeries().getId()).containsOnly(rows.getFirst().getSeries().getId());
        assertThat(transactionService.expenseTotal(userId, LocalDate.of(2026, 2, 1), LocalDate.of(2026, 2, 28), "EUR"))
                .as("each month counts only its own installment").isEqualByComparingTo("33.33");
    }

    @Test
    void theLedgerShowsEachInstallmentsPosition() throws Exception {
        buyTvInThreeInstallments();

        String february = mockMvc.perform(get("/transactions").param("period", "2026-02")
                        .with(user(TestUsers.principal(userId))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(february).contains(">2/3<").contains("Cuota 2 de 3").doesNotContain(">1/3<");
    }

    @Test
    void deletingThisAndTheFollowingOnesKeepsTheEarlierOnes() throws Exception {
        buyTvInThreeInstallments();
        Transaction second = installments().get(1);

        mockMvc.perform(post("/transactions/" + second.getId() + "/delete").with(csrf())
                        .with(user(TestUsers.principal(userId))).param("scope", "THIS_AND_FOLLOWING"))
                .andExpect(status().is3xxRedirection());

        assertThat(installments()).extracting(Transaction::getInstallmentNumber).containsExactly(1);
        assertThat(seriesRepository.findByIdAndUserId(second.getSeries().getId(), userId)).isPresent();
    }

    @Test
    void deletingTheLastRemainingInstallmentDeletesTheSeries() throws Exception {
        buyTvInThreeInstallments();
        List<Transaction> rows = installments();
        Long seriesId = rows.getFirst().getSeries().getId();

        mockMvc.perform(post("/transactions/" + rows.get(2).getId() + "/delete").with(csrf())
                .with(user(TestUsers.principal(userId))).param("scope", "ONLY_THIS"));
        assertThat(seriesRepository.findByIdAndUserId(seriesId, userId)).isPresent();
        mockMvc.perform(post("/transactions/" + rows.get(0).getId() + "/delete").with(csrf())
                .with(user(TestUsers.principal(userId))).param("scope", "THIS_AND_FOLLOWING"));

        assertThat(installments()).isEmpty();
        assertThat(seriesRepository.findByIdAndUserId(seriesId, userId)).isEmpty();
    }

    @Test
    void editingAnInstallmentChangesOnlyThatRow() throws Exception {
        buyTvInThreeInstallments();
        Transaction second = installments().get(1);

        mockMvc.perform(post("/transactions/" + second.getId()).with(csrf()).with(user(TestUsers.principal(userId)))
                        .param("type", "EXPENSE").param("amount", "40.00").param("currency", "EUR")
                        .param("date", "2026-02-28").param("concept", "TV").param("categoryId", home.getId().toString()))
                .andExpect(status().is3xxRedirection());

        assertThat(installments()).extracting(Transaction::getAmount).containsExactly(new BigDecimal("33.33"),
                new BigDecimal("40.00"), new BigDecimal("33.34"));
        assertThat(installments().get(1).getInstallmentNumber()).isEqualTo(2);
        assertThat(installments().get(1).getSeries().getId()).isEqualTo(second.getSeries().getId());
    }

    @Test
    void anotherUserCannotDeleteTheInstallments() throws Exception {
        buyTvInThreeInstallments();
        Transaction first = installments().getFirst();

        mockMvc.perform(post("/transactions/" + first.getId() + "/delete").with(csrf())
                        .with(user(TestUsers.principal(otherId))).param("scope", "THIS_AND_FOLLOWING"))
                .andExpect(status().isNotFound());

        assertThat(installments()).hasSize(3);
    }

    @Test
    void anIncomeCanBeCollectedInInstallments_withoutACategory() throws Exception {
        mockMvc.perform(post("/transactions").with(csrf()).with(user(TestUsers.principal(userId)))
                        .param("type", "INCOME").param("amount", "100.00").param("currency", "EUR")
                        .param("date", "2026-01-31").param("concept", "Web service")
                        .param("installments", "true").param("installmentCount", "3"))
                .andExpect(status().is3xxRedirection());

        assertThat(installments()).hasSize(3).allSatisfy(income -> {
            assertThat(income.getType()).isEqualTo(TransactionType.INCOME);
            assertThat(income.getCategory()).isNull();
        });
        assertThat(installments()).extracting(Transaction::getAmount)
                .usingElementComparator(BigDecimal::compareTo)
                .containsExactly(new BigDecimal("33.33"), new BigDecimal("33.33"), new BigDecimal("33.34"));
    }
}
