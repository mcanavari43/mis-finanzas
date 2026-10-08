package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.support.TestUsers;
import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.domain.Transaction;
import com.misfinanzas.expensetracker.domain.TransactionType;
import com.misfinanzas.expensetracker.repository.TransactionRepository;
import com.misfinanzas.expensetracker.service.TransactionService;
import com.misfinanzas.expensetracker.service.TransactionService.CurrencySummary;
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
import java.time.YearMonth;
import java.util.List;
import java.util.Optional;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(TransactionController.class)
@ImportAutoConfiguration(MessageSourceAutoConfiguration.class)
@Import(PinnedClockConfig.class)
class LedgerFilteringControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private TransactionService transactionService;

    @MockBean
    private TransactionRepository transactionRepository;

    @Test
    void list_defaultsToCurrentMonth_queriedInTheDatabase() throws Exception {
        YearMonth month = PinnedClockConfig.CURRENT_MONTH;

        mockMvc.perform(get("/transactions").with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andExpect(model().attribute("previousPeriod", month.minusMonths(1).toString()))
                .andExpect(model().attribute("nextPeriod", month.plusMonths(1).toString()))
                .andExpect(model().attribute("rangeNotice", (Object) null));

        verify(transactionService).transactionsInPeriod(month.atDay(1), month.atEndOfMonth());
        verify(transactionService).ledgerSummary(month.atDay(1), month.atEndOfMonth());
    }

    @Test
    void list_navigatesByPeriod_withPrevAndNextLinks() throws Exception {
        mockMvc.perform(get("/transactions").with(user(TestUsers.principal(1))).param("period", "2026-01"))
                .andExpect(status().isOk())
                .andExpect(content().string(allOf(
                        containsString("href=\"/transactions?period=2025-12\""),
                        containsString("href=\"/transactions?period=2026-02\""))));

        verify(transactionService).transactionsInPeriod(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 31));
    }

    @Test
    void list_customRangeWinsOverPeriod_andReversedBoundsAreSwapped() throws Exception {
        Transaction tx = new Transaction(TransactionType.EXPENSE, new BigDecimal("9.99"), "EUR",
                LocalDate.of(2026, 2, 14), "Cines Yelmo", new Category("Ocio", "ocio"));
        when(transactionService.transactionsInPeriod(any(), any())).thenReturn(List.of(tx));

        mockMvc.perform(get("/transactions").with(user(TestUsers.principal(1))).param("period", "2025-01")
                        .param("from", "2026-03-10").param("to", "2026-02-01"))
                .andExpect(status().isOk())
                .andExpect(content().string(allOf(
                        containsString("value=\"2026-02-01\""),
                        containsString("value=\"2026-03-10\""),
                        containsString("from=2026-02-01&amp;to=2026-03-10"),
                        containsString("<details class=\"range-picker\" open"))));

        verify(transactionService).transactionsInPeriod(LocalDate.of(2026, 2, 1), LocalDate.of(2026, 3, 10));
    }

    @Test
    void list_fallsBackToCurrentMonthWithNotice_whenRangeIsIncomplete() throws Exception {
        YearMonth month = PinnedClockConfig.CURRENT_MONTH;

        mockMvc.perform(get("/transactions").with(user(TestUsers.principal(1))).param("from", "2026-02-01"))
                .andExpect(status().isOk())
                .andExpect(content().string(
                        containsString("El rango de fechas no es válido. Se muestra el mes actual.")));

        verify(transactionService).transactionsInPeriod(month.atDay(1), month.atEndOfMonth());
    }

    @Test
    void list_fallsBackWithNotice_whenRangeIsUnparsableOrTooLong() throws Exception {
        mockMvc.perform(get("/transactions").with(user(TestUsers.principal(1))).param("from", "2026-13-01").param("to", "nope"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("El rango de fechas no es válido.")));

        mockMvc.perform(get("/transactions").with(user(TestUsers.principal(1))).param("from", "2020-01-01").param("to", "2026-01-02"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("El rango no puede superar los 5 años.")));
    }

    @Test
    void list_showsOneSummaryLinePerCurrency() throws Exception {
        when(transactionService.ledgerSummary(any(), any())).thenReturn(List.of(
                new CurrencySummary("EUR", new BigDecimal("2400.00"), new BigDecimal("1234.50"), 31),
                new CurrencySummary("USD", BigDecimal.ZERO, new BigDecimal("612.40"), 5)));

        mockMvc.perform(get("/transactions").with(user(TestUsers.principal(1))).param("period", "2026-07"))
                .andExpect(status().isOk())
                .andExpect(content().string(allOf(
                        containsString("<span class=\"summary-currency\">EUR</span>"),
                        containsString("<span class=\"summary-currency\">USD</span>"),
                        containsString("2.400,00"),
                        containsString("1.234,50"),
                        containsString("612,40"),
                        containsString(">31<"),
                        containsString(">5<"))));
    }

    @Test
    void list_showsEmptyStateAndNoSummary_whenRangeHasNoTransactions() throws Exception {
        mockMvc.perform(get("/transactions").with(user(TestUsers.principal(1))).param("period", "2019-01"))
                .andExpect(status().isOk())
                .andExpect(content().string(allOf(
                        containsString("No hay movimientos en este período."),
                        not(containsString("summary-row")))));
    }

    @Test
    void editForm_carriesValidRangeAsHiddenFields() throws Exception {
        Transaction tx = new Transaction(TransactionType.EXPENSE, new BigDecimal("10.00"), "EUR",
                LocalDate.of(2026, 3, 2), "Farmacia", new Category("Salud", "salud"));
        when(transactionRepository.findById(4L)).thenReturn(Optional.of(tx));

        mockMvc.perform(get("/transactions/4/edit").with(user(TestUsers.principal(1))).param("from", "2026-03-01").param("to", "2026-03-31"))
                .andExpect(status().isOk())
                .andExpect(content().string(allOf(
                        containsString("<input type=\"hidden\" name=\"from\" value=\"2026-03-01\"/>"),
                        containsString("<input type=\"hidden\" name=\"to\" value=\"2026-03-31\"/>"),
                        containsString("href=\"/transactions?from=2026-03-01&amp;to=2026-03-31\""))));
    }

    @Test
    void update_redirectsBackToCarriedPeriod() throws Exception {
        mockMvc.perform(post("/transactions/1").with(csrf()).with(user(TestUsers.principal(1)))
                        .param("type", "EXPENSE").param("amount", "25.00").param("currency", "EUR")
                        .param("date", "2026-06-15").param("concept", "Mercadona").param("category", "Supermercado")
                        .param("period", "2026-03"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/transactions?period=2026-03"));
    }

    @Test
    void update_redirectsBackToCarriedCustomRange() throws Exception {
        mockMvc.perform(post("/transactions/1").with(csrf()).with(user(TestUsers.principal(1)))
                        .param("type", "INCOME").param("amount", "25.00").param("currency", "EUR")
                        .param("date", "2026-06-15").param("concept", "Refund")
                        .param("from", "2026-06-30").param("to", "2026-06-01"))
                .andExpect(redirectedUrl("/transactions?from=2026-06-01&to=2026-06-30"));
    }

    @Test
    void delete_redirectsBackToCarriedRange_andNeverOffSite() throws Exception {
        mockMvc.perform(post("/transactions/7/delete").with(csrf()).with(user(TestUsers.principal(1))).param("period", "2025-11"))
                .andExpect(redirectedUrl("/transactions?period=2025-11"));

        mockMvc.perform(post("/transactions/7/delete").with(csrf()).with(user(TestUsers.principal(1))).param("from", "https://evil.example.com").param("to", "x"))
                .andExpect(redirectedUrl("/transactions"));

        mockMvc.perform(post("/transactions/7/delete").with(csrf()).with(user(TestUsers.principal(1))).param("period", "//evil.example.com"))
                .andExpect(redirectedUrl("/transactions?period=" + PinnedClockConfig.CURRENT_MONTH));
    }
}
