package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.service.DefaultCurrencyService;
import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.domain.Transaction;
import com.misfinanzas.expensetracker.domain.TransactionSeries;
import com.misfinanzas.expensetracker.domain.TransactionType;
import com.misfinanzas.expensetracker.service.DeleteScope;
import com.misfinanzas.expensetracker.service.InstallmentPlan;
import com.misfinanzas.expensetracker.service.TransactionCommand;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

/** The new-expense form can split an expense into monthly installments; the ledger shows them and their edit page deletes them. */
@WebMvcTest(TransactionController.class)
@ImportAutoConfiguration(MessageSourceAutoConfiguration.class)
@Import({PinnedClockConfig.class, ViewerCurrencyResolver.class})
class TransactionInstallmentsControllerTest {

    private static final TransactionCommand TV = new TransactionCommand(new BigDecimal("1200.00"), "EUR",
            LocalDate.of(2026, 6, 15), "TV", 4L, null);

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private DefaultCurrencyService currencyPreference;

    @MockitoBean
    private TransactionService transactionService;

    private static MockHttpServletRequestBuilder tvInInstallments() {
        return post("/transactions").with(csrf()).with(user(TestUsers.principal(1)))
                .param("type", "EXPENSE").param("amount", "1200.00").param("currency", "EUR")
                .param("date", "2026-06-15").param("concept", "TV").param("categoryId", "4")
                .param("installments", "true");
    }

    @Test
    void create_inInstallments_withoutAStartMonth_savesTheSeriesAndShowsTheFirstMonth() throws Exception {
        mockMvc.perform(tvInInstallments().param("installmentCount", "12").param("installmentStart", ""))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/transactions?period=2026-06"));

        verify(transactionService).saveInstallments(eq(1L), eq(TransactionType.EXPENSE), eq(TV), eq(12), isNull());
        verify(transactionService, never()).save(anyLong(), any(), any());
    }

    @Test
    void create_inInstallments_withAStartMonth_startsThere() throws Exception {
        mockMvc.perform(tvInInstallments().param("installmentCount", "3").param("installmentStart", "2026-09"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/transactions?period=2026-09"));

        verify(transactionService).saveInstallments(1L, TransactionType.EXPENSE, TV, 3, YearMonth.of(2026, 9));
    }

    @Test
    void create_withoutTheInstallmentsOption_ignoresAnInstallmentCount() throws Exception {
        mockMvc.perform(post("/transactions").with(csrf()).with(user(TestUsers.principal(1)))
                        .param("type", "EXPENSE").param("amount", "1200.00").param("currency", "EUR")
                        .param("date", "2026-06-15").param("concept", "TV").param("categoryId", "4")
                        .param("installmentCount", "12"))
                .andExpect(status().is3xxRedirection());

        verify(transactionService).save(1L, TransactionType.EXPENSE, TV);
        verify(transactionService, never()).saveInstallments(anyLong(), any(), any(), anyInt(), any());
    }

    @Test
    void create_inInstallments_acceptsAnIncome_collectedInInstallments() throws Exception {
        mockMvc.perform(post("/transactions").with(csrf()).with(user(TestUsers.principal(1)))
                        .param("type", "INCOME").param("amount", "900.00").param("currency", "EUR")
                        .param("date", "2026-06-15").param("concept", "Web service")
                        .param("installments", "true").param("installmentCount", "3"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/transactions?period=2026-06"));

        verify(transactionService).saveInstallments(eq(1L), eq(TransactionType.INCOME), any(), eq(3), isNull());
        verify(transactionService, never()).save(anyLong(), any(), any());
    }

    @Test
    void newForm_labelsTheOption_forPayingAndForCollecting() throws Exception {
        String html = mockMvc.perform(get("/transactions/new").with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(html).contains("Pagar en cuotas").contains("Cobrar en cuotas")
                .doesNotContain("fecha del gasto");
    }

    @Test
    void create_inInstallments_requiresACount() throws Exception {
        mockMvc.perform(tvInInstallments().param("installmentCount", ""))
                .andExpect(status().isOk())
                .andExpect(model().attributeHasFieldErrorCode("form", "installmentCount",
                        "installments.count.required"));

        verify(transactionService, never()).saveInstallments(anyLong(), any(), any(), anyInt(), any());
    }

    @Test
    void create_inInstallments_rejectsACountOutsideTwoToSixty_withALocalizedMessage() throws Exception {
        for (String count : new String[] {"1", "61", "0", "-4"}) {
            String html = mockMvc.perform(tvInInstallments().param("installmentCount", count))
                    .andExpect(status().isOk())
                    .andExpect(model().attributeHasFieldErrorCode("form", "installmentCount",
                            "installments.count.range"))
                    .andReturn().getResponse().getContentAsString();
            assertThat(html).as(count).contains("El número de cuotas debe estar entre 2 y 60.");
        }

        verify(transactionService, never()).saveInstallments(anyLong(), any(), any(), anyInt(), any());
    }

    @Test
    void create_inInstallments_rejectsATotalTooSmallToGiveEachInstallmentACent() throws Exception {
        mockMvc.perform(post("/transactions").with(csrf()).with(user(TestUsers.principal(1)))
                        .param("type", "EXPENSE").param("amount", "0.05").param("currency", "EUR")
                        .param("date", "2026-06-15").param("categoryId", "4")
                        .param("installments", "true").param("installmentCount", "6"))
                .andExpect(status().isOk())
                .andExpect(model().attributeHasFieldErrorCode("form", "installmentCount",
                        "installments.amount.tooSmall"));

        verify(transactionService, never()).saveInstallments(anyLong(), any(), any(), anyInt(), any());
    }

    @Test
    void create_inInstallments_aBadStartMonthIsAFieldError() throws Exception {
        mockMvc.perform(tvInInstallments().param("installmentCount", "3").param("installmentStart", "2026-13"))
                .andExpect(status().isOk())
                .andExpect(model().attributeHasFieldErrors("form", "installmentStart"));

        verify(transactionService, never()).saveInstallments(anyLong(), any(), any(), anyInt(), any());
    }

    @Test
    void create_inInstallments_rejectsAStartMonthOutsideTheYearsTheLedgerShows() throws Exception {
        for (String start : new String[] {"1899-12", "2201-01", "2200-12"}) {
            String html = mockMvc.perform(tvInInstallments().param("installmentCount", "3")
                            .param("installmentStart", start))
                    .andExpect(status().isOk())
                    .andExpect(model().attributeHasFieldErrorCode("form", "installmentStart",
                            "installments.start.range"))
                    .andReturn().getResponse().getContentAsString();
            // Years are passed as text: MessageFormat would print 1900 as "1.900" in Spanish.
            assertThat(html).as(start).contains("Todas las cuotas tienen que caer entre 1900 y 2200.");
        }

        verify(transactionService, never()).saveInstallments(anyLong(), any(), any(), anyInt(), any());
    }

    @Test
    void create_inInstallments_withoutAStartMonth_alsoChecksTheYearsFromTheExpenseDate() throws Exception {
        mockMvc.perform(post("/transactions").with(csrf()).with(user(TestUsers.principal(1)))
                        .param("type", "EXPENSE").param("amount", "1200.00").param("currency", "EUR")
                        .param("date", "2200-12-15").param("concept", "TV").param("categoryId", "4")
                        .param("installments", "true").param("installmentCount", "3"))
                .andExpect(status().isOk())
                .andExpect(model().attributeHasFieldErrorCode("form", "installmentStart",
                        "installments.start.range"));

        verify(transactionService, never()).saveInstallments(anyLong(), any(), any(), anyInt(), any());
    }

    @Test
    void theInstallmentYearBoundsAreTheLedgersOwn() {
        assertThat(InstallmentPlan.MIN_YEAR).isEqualTo(PeriodResolver.MIN_YEAR);
        assertThat(InstallmentPlan.MAX_YEAR).isEqualTo(PeriodResolver.MAX_YEAR);
    }

    @Test
    void newForm_offersTheInstallmentOptions_inSpanishAndItalian() throws Exception {
        String es = mockMvc.perform(get("/transactions/new").with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String it = mockMvc.perform(get("/transactions/new").with(user(TestUsers.principal(1)))
                        .locale(Locale.ITALIAN).header("Accept-Language", "it"))
                .andReturn().getResponse().getContentAsString();

        assertThat(es).containsPattern("<input[^>]*type=\"checkbox\"[^>]*name=\"installments\"")
                .containsPattern("<input[^>]*type=\"number\"[^>]*name=\"installmentCount\"")
                .containsPattern("<input[^>]*type=\"month\"[^>]*name=\"installmentStart\"")
                .contains("Pagar en cuotas");
        // No native min/max: the field can be hidden while invalid, and the browser would then block the
        // submit with no visible message. FormValidation enforces 2..60 instead.
        assertThat(es).doesNotContainPattern("<input(?=[^>]*name=\"installmentCount\")[^>]*\\s(min|max)=");
        assertThat(it).contains("Paga a rate");
    }

    @Test
    void newForm_stacksTheInstallmentFields_inTheirOwnBlock_belowTheCheckbox() throws Exception {
        String html = mockMvc.perform(get("/transactions/new").with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        Matcher fieldset = Pattern.compile("<fieldset[^>]*class=\"[^\"]*installments[^\"]*\"[^>]*>(.*?)</fieldset>",
                Pattern.DOTALL).matcher(html);
        assertThat(fieldset.find()).isTrue();
        String block = fieldset.group(1);
        // Shown only while the checkbox is checked (CSS :has()), stacked rather than side by side.
        assertThat(block).doesNotContain("field-row")
                .containsPattern("(?s)name=\"installments\".*class=\"installments-fields\".*"
                        + "name=\"installmentCount\".*name=\"installmentStart\"");
    }

    @Test
    void newForm_keepsTheInstallmentFieldsVisible_whenOneOfThemHasAnError_evenUnchecked() throws Exception {
        String html = mockMvc.perform(post("/transactions").with(csrf()).with(user(TestUsers.principal(1)))
                        .param("type", "EXPENSE").param("amount", "1200.00").param("currency", "EUR")
                        .param("date", "2026-06-15").param("concept", "TV").param("categoryId", "4")
                        .param("installmentCount", "abc"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(html).containsPattern("class=\"installments-fields is-open\"");
    }

    // ---------- existing installments ----------

    private static Transaction installment(long id, int number, int count) {
        TransactionSeries series = TransactionSeries.installments(1L, new BigDecimal("1200.00"), count,
                LocalDate.of(2026, 4, 15));
        ReflectionTestUtils.setField(series, "id", 40L);
        Transaction transaction = new Transaction(1L, TransactionType.EXPENSE, new BigDecimal("100.00"), "EUR",
                LocalDate.of(2026, 6, 15), "TV", new Category(1L, "Hogar", "hogar"), series, number);
        ReflectionTestUtils.setField(transaction, "id", id);
        return transaction;
    }

    @Test
    void editForm_ofAnInstallment_saysOnlyThatOneChanges_andOffersNoInstallmentOptions() throws Exception {
        when(transactionService.find(1L, 9L)).thenReturn(installment(9, 3, 12));

        String html = mockMvc.perform(get("/transactions/9/edit").with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(html).contains("Estás editando solo la cuota 3 de 12.")
                .doesNotContain("name=\"installmentCount\"");
    }

    @Test
    void update_ofAnInstallment_ignoresInstallmentOptions_andEditsOnlyThatRow() throws Exception {
        mockMvc.perform(post("/transactions/9").with(csrf()).with(user(TestUsers.principal(1)))
                        .param("type", "EXPENSE").param("amount", "1200.00").param("currency", "EUR")
                        .param("date", "2026-06-15").param("concept", "TV").param("categoryId", "4")
                        .param("installments", "true").param("installmentCount", "1"))
                .andExpect(status().is3xxRedirection());

        verify(transactionService).edit(1L, 9L, TV);
        verify(transactionService, never()).saveInstallments(anyLong(), any(), any(), anyInt(), any());
    }

    @Test
    void ledger_showsTheInstallmentPosition_andOnlyAnEditLinkForIt() throws Exception {
        Transaction plain = new Transaction(1L, TransactionType.EXPENSE, new BigDecimal("4.00"), "EUR",
                LocalDate.of(2026, 6, 15), "Café", new Category(1L, "Ocio", "ocio"));
        ReflectionTestUtils.setField(plain, "id", 8L);
        when(transactionService.transactionsInPeriod(eq(1L), any(), any()))
                .thenReturn(List.of(installment(9, 3, 12), plain));

        String html = mockMvc.perform(get("/transactions").with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(html).contains(">3/12<").contains("Cuota 3 de 12")
                .contains("/transactions/9/edit")
                .doesNotContain("/transactions/9/delete")
                .doesNotContain("name=\"scope\"");
        // A plain row keeps its own delete button.
        assertThat(html).contains("action=\"/transactions/8/delete\"")
                .containsPattern("<button[^>]*type=\"submit\"[^>]*>Eliminar<");
        // The concept is the user's text, never "TV 3/12".
        assertThat(html).doesNotContain("TV 3/12");
    }

    /** The delete form of the edit page, which must stand on its own (no nested forms). */
    private static String deleteForm(String html, long id) {
        Matcher matcher = Pattern.compile("<form[^>]*action=\"/transactions/" + id + "/delete\"[^>]*>(.*?)</form>",
                Pattern.DOTALL).matcher(html);
        assertThat(matcher.find()).as("delete form").isTrue();
        return matcher.group();
    }

    /** The edit form of the edit page, up to its own closing tag. */
    private static String editForm(String html, long id) {
        Matcher matcher = Pattern.compile("<form[^>]*action=\"/transactions/" + id + "\"[^>]*>(.*?)</form>",
                Pattern.DOTALL).matcher(html);
        assertThat(matcher.find()).as("edit form").isTrue();
        return matcher.group();
    }

    @Test
    void editForm_ofAnInstallment_offersBothDeleteScopes_inItsOwnForm_returningToTheLedgerMonth() throws Exception {
        when(transactionService.find(1L, 9L)).thenReturn(installment(9, 3, 12));

        String html = mockMvc.perform(get("/transactions/9/edit").param("period", "2026-06")
                        .with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        String delete = deleteForm(html, 9);
        assertThat(delete).contains("method=\"post\"")
                .contains("data-confirm=\"¿Eliminar las cuotas elegidas?")
                .containsPattern("<input[^>]*name=\"period\"[^>]*value=\"2026-06\"")
                .containsPattern("<button[^>]*name=\"scope\"[^>]*value=\"ONLY_THIS\"[^>]*>Eliminar esta cuota<")
                .containsPattern("<button[^>]*name=\"scope\"[^>]*value=\"THIS_AND_FOLLOWING\"[^>]*>"
                        + "Eliminar esta y las siguientes<");
        assertThat(editForm(html, 9)).doesNotContain("/delete").doesNotContain("name=\"scope\"");
        assertThat(html.indexOf(delete)).as("below the edit form").isGreaterThan(html.indexOf(editForm(html, 9)));
    }

    @Test
    void editForm_ofAnInstallment_carriesACustomLedgerRangeToTheDeleteForm() throws Exception {
        when(transactionService.find(1L, 9L)).thenReturn(installment(9, 3, 12));

        String html = mockMvc.perform(get("/transactions/9/edit").param("from", "2026-05-01").param("to", "2026-06-30")
                        .with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(deleteForm(html, 9))
                .containsPattern("<input[^>]*name=\"from\"[^>]*value=\"2026-05-01\"")
                .containsPattern("<input[^>]*name=\"to\"[^>]*value=\"2026-06-30\"")
                .doesNotContain("name=\"period\"");
    }

    @Test
    void editForm_ofTheLastInstallment_hasNoFollowingOnesToDelete() throws Exception {
        when(transactionService.find(1L, 9L)).thenReturn(installment(9, 12, 12));

        String html = mockMvc.perform(get("/transactions/9/edit").with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(deleteForm(html, 9)).contains("value=\"ONLY_THIS\"");
        assertThat(html).doesNotContain("THIS_AND_FOLLOWING");
    }

    @Test
    void editForm_ofAPlainTransaction_offersNoInstallmentDelete() throws Exception {
        Transaction plain = new Transaction(1L, TransactionType.EXPENSE, new BigDecimal("4.00"), "EUR",
                LocalDate.of(2026, 6, 15), "Café", new Category(1L, "Ocio", "ocio"));
        ReflectionTestUtils.setField(plain, "id", 8L);
        when(transactionService.find(1L, 8L)).thenReturn(plain);

        String html = mockMvc.perform(get("/transactions/8/edit").with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(html).doesNotContain("/transactions/8/delete").doesNotContain("name=\"scope\"");
    }

    @Test
    void delete_withAScope_passesItToTheService() throws Exception {
        mockMvc.perform(post("/transactions/9/delete").with(csrf()).with(user(TestUsers.principal(1)))
                        .param("scope", "THIS_AND_FOLLOWING").param("period", "2026-06"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/transactions?period=2026-06"));

        verify(transactionService).delete(1L, 9L, DeleteScope.THIS_AND_FOLLOWING);
    }

    @Test
    void delete_withoutAScope_deletesOnlyThatTransaction() throws Exception {
        mockMvc.perform(post("/transactions/9/delete").with(csrf()).with(user(TestUsers.principal(1))))
                .andExpect(status().is3xxRedirection());

        verify(transactionService).delete(1L, 9L, DeleteScope.ONLY_THIS);
    }

    @Test
    void delete_withAnUnknownScope_isABadRequestAndDeletesNothing() throws Exception {
        mockMvc.perform(post("/transactions/9/delete").with(csrf()).with(user(TestUsers.principal(1)))
                        .param("scope", "EVERYTHING"))
                .andExpect(status().isBadRequest());

        verify(transactionService, never()).delete(anyLong(), any(), any());
    }
}
