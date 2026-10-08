package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.support.TestUsers;
import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.domain.Transaction;
import com.misfinanzas.expensetracker.domain.TransactionType;
import com.misfinanzas.expensetracker.repository.TransactionRepository;
import com.misfinanzas.expensetracker.service.TransactionCommand;
import com.misfinanzas.expensetracker.service.TransactionService;
import com.misfinanzas.expensetracker.support.PinnedClockConfig;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.context.MessageSourceAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

@WebMvcTest(TransactionController.class)
@ImportAutoConfiguration(MessageSourceAutoConfiguration.class)
@Import(PinnedClockConfig.class)
class TransactionControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private TransactionService transactionService;

    @MockBean
    private TransactionRepository transactionRepository;

    @Test
    void newForm_rendersConfirmView_withRequestedType() throws Exception {
        mockMvc.perform(get("/transactions/new").with(user(TestUsers.principal(1))).param("type", "INCOME"))
                .andExpect(status().isOk())
                .andExpect(view().name("confirm"));
    }

    @Test
    void create_savesTransactionThroughService() throws Exception {
        mockMvc.perform(post("/transactions").with(csrf()).with(user(TestUsers.principal(1)))
                        .param("type", "INCOME")
                        .param("amount", "1500.00")
                        .param("currency", "EUR")
                        .param("date", "2026-06-01")
                        .param("concept", "Salary"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/transactions?period=2026-06"));

        verify(transactionService).save(eq(TransactionType.INCOME), eq(new TransactionCommand(
                new BigDecimal("1500.00"), "EUR", LocalDate.of(2026, 6, 1), "Salary", null)));
    }

    @Test
    void create_rejectsCurrencyLongerThanThreeLetters_withLocalizedMessage() throws Exception {
        mockMvc.perform(post("/transactions").with(csrf()).with(user(TestUsers.principal(1)))
                        .param("type", "INCOME")
                        .param("amount", "1500.00")
                        .param("currency", "EURO")
                        .param("date", "2026-06-01")
                        .param("concept", "Salary"))
                .andExpect(status().isOk())
                .andExpect(view().name("confirm"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString(
                        "La moneda debe ser un código de 3 letras (p. ej., EUR).")));

        verify(transactionService, org.mockito.Mockito.never()).save(any(), any());
    }

    @Test
    void create_normalizesLowercaseCurrency() throws Exception {
        mockMvc.perform(post("/transactions").with(csrf()).with(user(TestUsers.principal(1)))
                        .param("type", "INCOME")
                        .param("amount", "1500.00")
                        .param("currency", " usd ")
                        .param("date", "2026-06-01")
                        .param("concept", "Salary"))
                .andExpect(status().is3xxRedirection());

        verify(transactionService).save(eq(TransactionType.INCOME), eq(new TransactionCommand(
                new BigDecimal("1500.00"), "USD", LocalDate.of(2026, 6, 1), "Salary", null)));
    }

    @Test
    void create_rendersConflictErrorPage_whenDatabaseRejectsTheWrite() throws Exception {
        when(transactionService.save(any(), any()))
                .thenThrow(new org.springframework.dao.DataIntegrityViolationException("value too long"));

        mockMvc.perform(post("/transactions").with(csrf()).with(user(TestUsers.principal(1)))
                        .param("type", "INCOME")
                        .param("amount", "1500.00")
                        .param("currency", "EUR")
                        .param("date", "2026-06-01")
                        .param("concept", "Salary"))
                .andExpect(status().isConflict())
                .andExpect(view().name("error"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString(
                        "No se pudieron guardar los datos")));
    }

    @Test
    void editForm_prefillsFormFromExistingTransaction() throws Exception {
        Category category = new Category("Farmacia", "farmacia");
        Transaction existing = new Transaction(TransactionType.EXPENSE, new BigDecimal("10.00"), "EUR",
                LocalDate.of(2026, 6, 1), "Farmacia Central", category);
        when(transactionRepository.findById(1L)).thenReturn(Optional.of(existing));

        mockMvc.perform(get("/transactions/1/edit").with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andExpect(view().name("confirm"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Farmacia Central")));
    }

    @Test
    void update_editsTransactionThroughService() throws Exception {
        mockMvc.perform(post("/transactions/1").with(csrf()).with(user(TestUsers.principal(1)))
                        .param("type", "EXPENSE")
                        .param("amount", "25.00")
                        .param("currency", "EUR")
                        .param("date", "2026-06-15")
                        .param("concept", "Mercadona")
                        .param("category", "Supermercado"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/transactions"));

        verify(transactionService).edit(eq(1L), eq(new TransactionCommand(
                new BigDecimal("25.00"), "EUR", LocalDate.of(2026, 6, 15), "Mercadona", "Supermercado")));
    }

    @Test
    void delete_removesTransactionThroughService() throws Exception {
        mockMvc.perform(post("/transactions/7/delete").with(csrf()).with(user(TestUsers.principal(1))))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/transactions"));

        verify(transactionService).delete(7L);
    }

    @Test
    void delete_withoutACsrfToken_isForbiddenAndChangesNothing() throws Exception {
        mockMvc.perform(post("/transactions/7/delete").with(user(TestUsers.principal(1))))
                .andExpect(status().isForbidden());

        verify(transactionService, never()).delete(7L);
    }

    @Test
    void create_rejectsNegativeAmount_andDoesNotPersist() throws Exception {
        mockMvc.perform(post("/transactions").with(csrf()).with(user(TestUsers.principal(1)))
                        .param("type", "INCOME")
                        .param("amount", "-5.00")
                        .param("currency", "EUR")
                        .param("date", "2026-06-01")
                        .param("concept", "Salary"))
                .andExpect(status().isOk())
                .andExpect(view().name("confirm"));

        verify(transactionService, never()).save(any(), any());
    }

    @Test
    void create_rejectsBlankConcept_andDoesNotPersist() throws Exception {
        mockMvc.perform(post("/transactions").with(csrf()).with(user(TestUsers.principal(1)))
                        .param("type", "INCOME")
                        .param("amount", "1500.00")
                        .param("currency", "EUR")
                        .param("date", "2026-06-01")
                        .param("concept", ""))
                .andExpect(status().isOk())
                .andExpect(view().name("confirm"));

        verify(transactionService, never()).save(any(), any());
    }

    @Test
    void create_rejectsBlankCategory_forExpense_andDoesNotPersist() throws Exception {
        mockMvc.perform(post("/transactions").with(csrf()).with(user(TestUsers.principal(1)))
                        .param("type", "EXPENSE")
                        .param("amount", "25.00")
                        .param("currency", "EUR")
                        .param("date", "2026-06-15")
                        .param("concept", "Mercadona")
                        .param("category", ""))
                .andExpect(status().isOk())
                .andExpect(view().name("confirm"));

        verify(transactionService, never()).save(any(), any());
    }

    @Test
    void create_showsTheLocalizedCategoryRequiredMessage_forBlankExpenseCategory() throws Exception {
        mockMvc.perform(post("/transactions").with(csrf()).with(user(TestUsers.principal(1)))
                        .header("Accept-Language", "es")
                        .param("type", "EXPENSE")
                        .param("amount", "25.00")
                        .param("currency", "EUR")
                        .param("date", "2026-06-15")
                        .param("concept", "Mercadona")
                        .param("category", ""))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString(
                        "La categoría es obligatoria para un gasto.")))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString(
                        "Category is required for an expense"))));
    }

    @Test
    void editForm_returnsCleanNotFound_whenIdDoesNotExist() throws Exception {
        when(transactionRepository.findById(999L)).thenReturn(Optional.empty());

        mockMvc.perform(get("/transactions/999/edit").with(user(TestUsers.principal(1))))
                .andExpect(status().isNotFound());
    }

    @Test
    void update_returnsCleanNotFound_whenIdDoesNotExist() throws Exception {
        org.mockito.Mockito.doThrow(new java.util.NoSuchElementException("Transaction not found: 999"))
                .when(transactionService).edit(eq(999L), any());

        mockMvc.perform(post("/transactions/999").with(csrf()).with(user(TestUsers.principal(1)))
                        .param("type", "EXPENSE")
                        .param("amount", "25.00")
                        .param("currency", "EUR")
                        .param("date", "2026-06-15")
                        .param("concept", "Mercadona")
                        .param("category", "Supermercado"))
                .andExpect(status().isNotFound());
    }

    @Test
    void delete_returnsCleanNotFound_whenIdDoesNotExist() throws Exception {
        org.mockito.Mockito.doThrow(new java.util.NoSuchElementException("Transaction not found: 999"))
                .when(transactionService).delete(999L);

        mockMvc.perform(post("/transactions/999/delete").with(csrf()).with(user(TestUsers.principal(1))))
                .andExpect(status().isNotFound());
    }

    @Test
    void list_rendersEmptyStateMessage_whenNoTransactions() throws Exception {
        when(transactionService.transactionsInPeriod(any(), any())).thenReturn(List.of());

        mockMvc.perform(get("/transactions").with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andExpect(view().name("ledger"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("No hay movimientos en este período.")));
    }

    @Test
    void list_rendersLedgerView_withAllTransactions() throws Exception {
        Transaction transaction = new Transaction(TransactionType.EXPENSE, new BigDecimal("42.50"), "EUR",
                LocalDate.of(2026, 6, 10), "Mercadona", new Category("Supermercado", "supermercado"));
        when(transactionService.transactionsInPeriod(any(), any())).thenReturn(List.of(transaction));

        mockMvc.perform(get("/transactions").with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andExpect(view().name("ledger"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Mercadona")));
    }
}
