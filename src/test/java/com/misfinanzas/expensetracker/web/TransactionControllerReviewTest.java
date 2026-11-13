package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.domain.Transaction;
import com.misfinanzas.expensetracker.service.DefaultCurrencyService;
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
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.NoSuchElementException;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The ledger "to review" filter and the mark-reviewed action (spec R21, R25, R26, R27). */
@WebMvcTest(TransactionController.class)
@ImportAutoConfiguration(MessageSourceAutoConfiguration.class)
@Import({PinnedClockConfig.class, ViewerCurrencyResolver.class})
class TransactionControllerReviewTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private DefaultCurrencyService currencyPreference;

    @MockitoBean
    private TransactionService transactionService;

    private static Transaction flagged(long id) {
        Transaction tx = Transaction.ingested(1L, new BigDecimal("12.50"), "EUR", LocalDate.of(2026, 6, 10),
                "Mercadona", null, null, "mercadona", Instant.parse("2026-06-10T10:00:00Z"));
        ReflectionTestUtils.setField(tx, "id", id);
        return tx;
    }

    @Test
    void theReviewFilterListsOnlyTheFlaggedRowsOfTheSelectedRange() throws Exception {
        when(transactionService.transactionsNeedingReview(eq(1L), any(), any())).thenReturn(List.of(flagged(5)));
        when(transactionService.reviewCount(eq(1L), any(), any())).thenReturn(1L);

        mockMvc.perform(get("/transactions").param("period", "2026-06").param("review", "true")
                        .with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andExpect(model().attribute("reviewOnly", true))
                .andExpect(content().string(containsString("Mercadona")))
                .andExpect(content().string(containsString("/transactions/5/reviewed")));

        verify(transactionService, never()).transactionsInPeriod(anyLong(), any(), any());
    }

    @Test
    void theFilterIsPreservedAcrossThePeriodLinks() throws Exception {
        when(transactionService.transactionsNeedingReview(eq(1L), any(), any())).thenReturn(List.of(flagged(5)));

        mockMvc.perform(get("/transactions").param("period", "2026-06").param("review", "true")
                        .with(user(TestUsers.principal(1))))
                .andExpect(content().string(containsString("period=2026-05&amp;review=true")))
                .andExpect(content().string(containsString("period=2026-07&amp;review=true")));
    }

    @Test
    void aFlaggedRowShowsTheIndicatorInTheFullLedgerAndTheFilterOffersTheCount() throws Exception {
        when(transactionService.transactionsInPeriod(eq(1L), any(), any())).thenReturn(List.of(flagged(5)));
        when(transactionService.reviewCount(eq(1L), any(), any())).thenReturn(1L);

        mockMvc.perform(get("/transactions").param("period", "2026-06").with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andExpect(model().attribute("reviewOnly", false))
                .andExpect(content().string(containsString("Por revisar")))
                .andExpect(content().string(containsString("review=true")));
    }

    @Test
    void withNothingToReviewThereIsNoFilterLinkAndNoIndicator() throws Exception {
        when(transactionService.transactionsInPeriod(eq(1L), any(), any())).thenReturn(List.of());
        when(transactionService.reviewCount(eq(1L), any(), any())).thenReturn(0L);

        mockMvc.perform(get("/transactions").with(user(TestUsers.principal(1))))
                .andExpect(content().string(not(containsString("review=true"))));
    }

    @Test
    void anEmptyReviewFilterSaysSo() throws Exception {
        when(transactionService.transactionsNeedingReview(eq(1L), any(), any())).thenReturn(List.of());

        mockMvc.perform(get("/transactions").param("review", "true").with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Nada por revisar en este período.")));
    }

    @Test
    void theCsvExportIgnoresTheReviewFilter() throws Exception {
        when(transactionService.transactionsInPeriod(eq(1L), any(), any())).thenReturn(List.of());

        mockMvc.perform(get("/transactions/export.csv").param("period", "2026-06").param("review", "true")
                        .with(user(TestUsers.principal(1))))
                .andExpect(status().isOk());

        verify(transactionService).transactionsInPeriod(eq(1L), any(), any());
        verify(transactionService, never()).transactionsNeedingReview(anyLong(), any(), any());
    }

    @Test
    void markReviewedActsOnTheUsersIdAndReturnsToTheSameRangeAndFilter() throws Exception {
        mockMvc.perform(post("/transactions/5/reviewed").param("period", "2026-06").param("review", "true")
                        .with(csrf()).with(user(TestUsers.principal(1))))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/transactions?period=2026-06&review=true"));

        verify(transactionService).markReviewed(1L, 5L);
    }

    @Test
    void markReviewedCarriesACustomRangeAndWithoutTheFilterReturnsToTheFullLedger() throws Exception {
        mockMvc.perform(post("/transactions/5/reviewed").param("from", "2026-06-01").param("to", "2026-06-15")
                        .with(csrf()).with(user(TestUsers.principal(1))))
                .andExpect(redirectedUrl("/transactions?from=2026-06-01&to=2026-06-15"));
        mockMvc.perform(post("/transactions/5/reviewed").with(csrf()).with(user(TestUsers.principal(1))))
                .andExpect(redirectedUrl("/transactions"));
    }

    @Test
    void markReviewedWithoutACsrfTokenIsForbiddenAndChangesNothing() throws Exception {
        mockMvc.perform(post("/transactions/5/reviewed").with(user(TestUsers.principal(1))))
                .andExpect(status().isForbidden());

        verify(transactionService, never()).markReviewed(anyLong(), any());
    }

    @Test
    void markReviewedOfAnIdThatIsNotTheUsersIsA404() throws Exception {
        doThrow(new NoSuchElementException("nope")).when(transactionService).markReviewed(1L, 99L);

        mockMvc.perform(post("/transactions/99/reviewed").with(csrf()).with(user(TestUsers.principal(1))))
                .andExpect(status().isNotFound());
    }

    @Test
    void theEditLinkOfTheReviewViewCarriesTheFilter() throws Exception {
        when(transactionService.transactionsNeedingReview(eq(1L), any(), any())).thenReturn(List.of(flagged(5)));

        mockMvc.perform(get("/transactions").param("period", "2026-06").param("review", "true")
                        .with(user(TestUsers.principal(1))))
                .andExpect(content().string(containsString("/transactions/5/edit?period=2026-06&amp;review=true")));
    }

    @Test
    void theEditFormKeepsTheFilterForTheSaveAndTheCancelLink() throws Exception {
        when(transactionService.find(1L, 5L)).thenReturn(flagged(5));

        mockMvc.perform(get("/transactions/5/edit").param("period", "2026-06").param("review", "true")
                        .with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("name=\"review\" value=\"true\"")))
                .andExpect(content().string(containsString("/transactions?period=2026-06&amp;review=true")));
    }

    @Test
    void anEditFormOpenedWithoutTheFilterCarriesNone() throws Exception {
        when(transactionService.find(1L, 5L)).thenReturn(flagged(5));

        mockMvc.perform(get("/transactions/5/edit").param("period", "2026-06").with(user(TestUsers.principal(1))))
                .andExpect(content().string(not(containsString("name=\"review\""))));
    }

    @Test
    void savingAnEditReturnsToTheSameRangeWithTheFilterStillOn() throws Exception {
        mockMvc.perform(post("/transactions/5").with(csrf()).with(user(TestUsers.principal(1)))
                        .param("type", "EXPENSE").param("amount", "25.00").param("currency", "EUR")
                        .param("date", "2026-06-15").param("concept", "Mercadona")
                        .param("newCategory", "Supermercado").param("period", "2026-06").param("review", "true"))
                .andExpect(redirectedUrl("/transactions?period=2026-06&review=true"));
    }
}
