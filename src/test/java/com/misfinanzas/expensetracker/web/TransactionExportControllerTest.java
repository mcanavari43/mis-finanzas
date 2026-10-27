package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.service.DefaultCurrencyService;
import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.domain.Transaction;
import com.misfinanzas.expensetracker.domain.TransactionType;
import com.misfinanzas.expensetracker.service.TransactionService;
import com.misfinanzas.expensetracker.support.PinnedClockConfig;
import com.misfinanzas.expensetracker.support.TestUsers;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.context.MessageSourceAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** {@code GET /transactions/export.csv}: the ledger's range as a download, only ever the current user's rows. */
@WebMvcTest(TransactionController.class)
@ImportAutoConfiguration(MessageSourceAutoConfiguration.class)
@Import({PinnedClockConfig.class, ViewerCurrencyResolver.class})
class TransactionExportControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private DefaultCurrencyService currencyPreference;

    @MockitoBean
    private TransactionService transactionService;

    @Test
    void export_isAUtf8CsvAttachmentNamedAfterTheMonth() throws Exception {
        Transaction tx = new Transaction(1L, TransactionType.EXPENSE, new BigDecimal("9.99"), "EUR",
                LocalDate.of(2026, 7, 14), "Cines Yelmo", new Category(1L, "Ocio", "ocio"));
        when(transactionService.transactionsInPeriod(eq(1L), any(), any())).thenReturn(List.of(tx));

        byte[] body = mockMvc.perform(get("/transactions/export.csv").with(user(TestUsers.principal(1)))
                        .param("period", "2026-07"))
                .andExpect(status().isOk())
                .andExpect(content().contentType("text/csv;charset=UTF-8"))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().string("Content-Disposition", "attachment; filename=\"transactions-2026-07.csv\""))
                .andReturn().getResponse().getContentAsByteArray();

        assertThat(new String(body, StandardCharsets.UTF_8))
                .startsWith(TransactionCsvWriter.BOM)
                .endsWith("\r\n2026-07-14;Gasto;Ocio;Cines Yelmo;9,99;EUR;\r\n");
        verify(transactionService).transactionsInPeriod(1L, LocalDate.of(2026, 7, 1), LocalDate.of(2026, 7, 31));
    }

    @Test
    void export_resolvesACustomRangeLikeTheLedger_swappingReversedBounds() throws Exception {
        mockMvc.perform(get("/transactions/export.csv").with(user(TestUsers.principal(1))).param("period", "2025-01")
                        .param("from", "2026-10-24").param("to", "2026-10-01"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition",
                        "attachment; filename=\"transactions-2026-10-01_2026-10-24.csv\""));

        verify(transactionService).transactionsInPeriod(1L, LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 24));
    }

    @Test
    void export_fallsBackToTheCurrentMonth_whenTheRangeIsInvalid() throws Exception {
        YearMonth month = PinnedClockConfig.CURRENT_MONTH;

        mockMvc.perform(get("/transactions/export.csv").with(user(TestUsers.principal(1)))
                        .param("from", "2026-02-01").param("to", "\"; filename=evil.exe"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition",
                        "attachment; filename=\"transactions-" + month + ".csv\""));

        verify(transactionService).transactionsInPeriod(1L, month.atDay(1), month.atEndOfMonth());
    }

    @Test
    void export_onlyEverLoadsTheSignedInUsersTransactions() throws Exception {
        mockMvc.perform(get("/transactions/export.csv").with(user(TestUsers.principal(2))).param("period", "2026-07"))
                .andExpect(status().isOk());

        verify(transactionService).transactionsInPeriod(2L, LocalDate.of(2026, 7, 1), LocalDate.of(2026, 7, 31));
        verify(transactionService, never()).transactionsInPeriod(eq(1L), any(), any());
    }

    @Test
    void export_requiresSignIn() throws Exception {
        mockMvc.perform(get("/transactions/export.csv").param("period", "2026-07"))
                .andExpect(status().isUnauthorized());

        verify(transactionService, never()).transactionsInPeriod(anyLong(), any(), any());
    }

    @Test
    void ledger_linksTheExportForTheRangeOnScreen() throws Exception {
        Transaction tx = new Transaction(1L, TransactionType.EXPENSE, new BigDecimal("9.99"), "EUR",
                LocalDate.of(2026, 2, 14), "Cines Yelmo", new Category(1L, "Ocio", "ocio"));
        when(transactionService.transactionsInPeriod(eq(1L), any(), any())).thenReturn(List.of(tx));

        mockMvc.perform(get("/transactions").with(user(TestUsers.principal(1))).param("period", "2026-02"))
                .andExpect(content().string(allOf(
                        containsString("href=\"/transactions/export.csv?period=2026-02\""),
                        containsString("download data-share-file"),
                        containsString("data-share-again=\"Tocá de nuevo para compartir\""),
                        containsString("data-share-failed=\"No se pudo exportar el CSV. Probá de nuevo.\""),
                        containsString("aria-live=\"polite\" data-share-status"),
                        containsString(">Exportar CSV</a>"))));
        mockMvc.perform(get("/transactions").with(user(TestUsers.principal(1)))
                        .param("from", "2026-02-01").param("to", "2026-03-10"))
                .andExpect(content().string(
                        containsString("href=\"/transactions/export.csv?from=2026-02-01&amp;to=2026-03-10\"")));
    }

    @Test
    void ledger_hidesTheExport_whenTheRangeHasNoTransactions() throws Exception {
        mockMvc.perform(get("/transactions").with(user(TestUsers.principal(1))).param("period", "2026-02"))
                .andExpect(content().string(not(containsString("export.csv"))));
    }
}
