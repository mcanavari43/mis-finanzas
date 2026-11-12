package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.service.DefaultCurrencyService;
import com.misfinanzas.expensetracker.support.TestUsers;
import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.domain.Transaction;
import com.misfinanzas.expensetracker.domain.TransactionType;
import com.misfinanzas.expensetracker.service.DeleteScope;
import com.misfinanzas.expensetracker.service.TransactionCommand;
import com.misfinanzas.expensetracker.service.TransactionService;
import com.misfinanzas.expensetracker.support.PinnedClockConfig;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.context.MessageSourceAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

@WebMvcTest(TransactionController.class)
@ImportAutoConfiguration(MessageSourceAutoConfiguration.class)
@Import({PinnedClockConfig.class, ViewerCurrencyResolver.class})
class TransactionControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private DefaultCurrencyService currencyPreference;

    @MockitoBean
    private TransactionService transactionService;

    @Test
    void newForm_startsInEuro_forAViewerOutsideArgentinaWithoutAPreference() throws Exception {
        mockMvc.perform(get("/transactions/new").with(user(TestUsers.principal(1)))
                        .cookie(new jakarta.servlet.http.Cookie("tz", "Europe/Madrid")))
                .andExpect(status().isOk())
                .andExpect(model().attribute("form", org.hamcrest.Matchers.hasProperty("currency",
                        org.hamcrest.Matchers.is("EUR"))));
    }

    @Test
    void newForm_startsInPesos_forAnArgentineTimeZoneWithoutAPreference() throws Exception {
        mockMvc.perform(get("/transactions/new").with(user(TestUsers.principal(1)))
                        .cookie(new jakarta.servlet.http.Cookie("tz", "America/Argentina/Buenos_Aires")))
                .andExpect(status().isOk())
                .andExpect(model().attribute("form", org.hamcrest.Matchers.hasProperty("currency",
                        org.hamcrest.Matchers.is("ARS"))))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("value=\"ARS\"")));
    }

    @Test
    void newForm_storedPreferenceWinsOverTheTimeZone() throws Exception {
        when(currencyPreference.preference(1L)).thenReturn(java.util.Optional.of("USD"));

        mockMvc.perform(get("/transactions/new").with(user(TestUsers.principal(1)))
                        .cookie(new jakarta.servlet.http.Cookie("tz", "America/Argentina/Buenos_Aires")))
                .andExpect(status().isOk())
                .andExpect(model().attribute("form", org.hamcrest.Matchers.hasProperty("currency",
                        org.hamcrest.Matchers.is("USD"))));
    }

    @Test
    void editForm_keepsTheMovementsOwnCurrency_notTheUsersDefault() throws Exception {
        when(currencyPreference.preference(1L)).thenReturn(java.util.Optional.of("ARS"));
        Transaction existing = new Transaction(1L, TransactionType.EXPENSE, new BigDecimal("10.00"), "EUR",
                LocalDate.of(2026, 6, 1), "Farmacia Central", new Category(1L, "Farmacia", "farmacia"));
        when(transactionService.find(1L, 1L)).thenReturn(existing);

        mockMvc.perform(get("/transactions/1/edit").with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andExpect(model().attribute("form", org.hamcrest.Matchers.hasProperty("currency",
                        org.hamcrest.Matchers.is("EUR"))));
    }

    @Test
    void newForm_rendersConfirmView_withRequestedType() throws Exception {
        mockMvc.perform(get("/transactions/new").with(user(TestUsers.principal(1))).param("type", "INCOME"))
                .andExpect(status().isOk())
                .andExpect(view().name("confirm"));
    }

    private static Category category(long id, String name) {
        Category category = new Category(1L, name, name.toLowerCase(java.util.Locale.ROOT));
        org.springframework.test.util.ReflectionTestUtils.setField(category, "id", id);
        return category;
    }

    @Test
    void newForm_offersTheUsersCategoriesInOrder_thenANewCategoryOption() throws Exception {
        when(transactionService.categories(1L)).thenReturn(List.of(category(3, "Ocio"), category(4, "Vivienda")));

        String html = mockMvc.perform(get("/transactions/new").with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        org.assertj.core.api.Assertions.assertThat(html)
                .containsPattern("(?s)<select id=\"categoryId\"[^>]*name=\"categoryId\"[^>]*data-category-select.*"
                        + "<option value=\"3\">Ocio</option>\\s*<option value=\"4\">Vivienda</option>\\s*"
                        + "<option value=\"\" data-new-category>\\+ Nueva categoría…</option>\\s*</select>")
                .containsPattern("<input id=\"newCategory\"[^>]*name=\"newCategory\"")
                .contains("data-new-category-field")
                .doesNotContain("name=\"category\"");
    }

    @Test
    void editForm_preselectsTheTransactionsCategory() throws Exception {
        Category ocio = category(3, "Ocio");
        when(transactionService.categories(1L)).thenReturn(List.of(ocio, category(4, "Vivienda")));
        when(transactionService.find(1L, 8L)).thenReturn(new Transaction(1L, TransactionType.EXPENSE,
                new BigDecimal("10.00"), "EUR", LocalDate.of(2026, 6, 1), "Cine", ocio));

        mockMvc.perform(get("/transactions/8/edit").with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.matchesRegex(
                        "(?s).*<option value=\"3\"\\s+selected=\"selected\">Ocio</option>.*")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString(
                        "<option value=\"4\">Vivienda</option>")));
    }

    @Test
    void create_withASelectedCategory_passesItsIdToTheService() throws Exception {
        mockMvc.perform(post("/transactions").with(csrf()).with(user(TestUsers.principal(1)))
                        .param("type", "EXPENSE").param("amount", "25.00").param("currency", "EUR")
                        .param("date", "2026-06-15").param("concept", "Mercadona").param("categoryId", "4"))
                .andExpect(status().is3xxRedirection());

        verify(transactionService).save(eq(1L), eq(TransactionType.EXPENSE), eq(new TransactionCommand(
                new BigDecimal("25.00"), "EUR", LocalDate.of(2026, 6, 15), "Mercadona", 4L, null)));
    }

    @Test
    void create_withANewCategoryName_passesTheNameToTheService() throws Exception {
        mockMvc.perform(post("/transactions").with(csrf()).with(user(TestUsers.principal(1)))
                        .param("type", "EXPENSE").param("amount", "25.00").param("currency", "EUR")
                        .param("date", "2026-06-15").param("concept", "Mercadona").param("categoryId", "")
                        .param("newCategory", "Farmacia"))
                .andExpect(status().is3xxRedirection());

        verify(transactionService).save(eq(1L), eq(TransactionType.EXPENSE), eq(new TransactionCommand(
                new BigDecimal("25.00"), "EUR", LocalDate.of(2026, 6, 15), "Mercadona", null, "Farmacia")));
    }

    @Test
    void create_withAForeignCategoryId_isA404() throws Exception {
        when(transactionService.save(anyLong(), any(), any()))
                .thenThrow(new java.util.NoSuchElementException("Category not found: 99"));

        mockMvc.perform(post("/transactions").with(csrf()).with(user(TestUsers.principal(1)))
                        .param("type", "EXPENSE").param("amount", "25.00").param("currency", "EUR")
                        .param("date", "2026-06-15").param("concept", "Mercadona").param("categoryId", "99"))
                .andExpect(status().isNotFound());
    }

    @Test
    void create_rerendersTheCategoryChoicesAfterAValidationError_keepingTheTypedNewName() throws Exception {
        when(transactionService.categories(1L)).thenReturn(List.of(category(3, "Ocio")));

        mockMvc.perform(post("/transactions").with(csrf()).with(user(TestUsers.principal(1)))
                        .param("type", "EXPENSE").param("amount", "").param("currency", "EUR")
                        .param("date", "2026-06-15").param("concept", "Mercadona").param("newCategory", "Farmacia"))
                .andExpect(status().isOk())
                .andExpect(view().name("confirm"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("<option value=\"3\">Ocio</option>")))
                .andExpect(content().string(org.hamcrest.Matchers.matchesRegex(
                        "(?s).*<input[^>]*name=\"newCategory\" value=\"Farmacia\".*")));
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

        verify(transactionService).save(eq(1L), eq(TransactionType.INCOME), eq(new TransactionCommand(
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

        verify(transactionService, org.mockito.Mockito.never()).save(anyLong(), any(), any());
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

        verify(transactionService).save(eq(1L), eq(TransactionType.INCOME), eq(new TransactionCommand(
                new BigDecimal("1500.00"), "USD", LocalDate.of(2026, 6, 1), "Salary", null)));
    }

    @Test
    void create_rendersConflictErrorPage_whenDatabaseRejectsTheWrite() throws Exception {
        when(transactionService.save(anyLong(), any(), any()))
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
        Category category = new Category(1L, "Farmacia", "farmacia");
        Transaction existing = new Transaction(1L, TransactionType.EXPENSE, new BigDecimal("10.00"), "EUR",
                LocalDate.of(2026, 6, 1), "Farmacia Central", category);
        when(transactionService.find(1L, 1L)).thenReturn(existing);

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
                        .param("newCategory", "Supermercado"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/transactions"));

        verify(transactionService).edit(eq(1L), eq(1L), eq(new TransactionCommand(
                new BigDecimal("25.00"), "EUR", LocalDate.of(2026, 6, 15), "Mercadona", "Supermercado")));
    }

    @Test
    void delete_removesTransactionThroughService() throws Exception {
        mockMvc.perform(post("/transactions/7/delete").with(csrf()).with(user(TestUsers.principal(1))))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/transactions"));

        verify(transactionService).delete(1L, 7L, DeleteScope.ONLY_THIS);
    }

    @Test
    void delete_withoutACsrfToken_isForbiddenAndChangesNothing() throws Exception {
        mockMvc.perform(post("/transactions/7/delete").with(user(TestUsers.principal(1))))
                .andExpect(status().isForbidden());

        verify(transactionService, never()).delete(anyLong(), any(), any());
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

        verify(transactionService, never()).save(anyLong(), any(), any());
    }

    @Test
    void create_acceptsABlankDescription_andSavesItAsAnEmptyString() throws Exception {
        mockMvc.perform(post("/transactions").with(csrf()).with(user(TestUsers.principal(1)))
                        .param("type", "INCOME")
                        .param("amount", "1500.00")
                        .param("currency", "EUR")
                        .param("date", "2026-06-01")
                        .param("concept", "   "))
                .andExpect(status().is3xxRedirection());

        verify(transactionService).save(eq(1L), eq(TransactionType.INCOME),
                org.mockito.ArgumentMatchers.argThat(command -> "".equals(command.concept())));
    }

    @Test
    void create_rejectsADescriptionLongerThanTheColumn_andDoesNotPersist() throws Exception {
        mockMvc.perform(post("/transactions").with(csrf()).with(user(TestUsers.principal(1)))
                        .param("type", "INCOME")
                        .param("amount", "1500.00")
                        .param("currency", "EUR")
                        .param("date", "2026-06-01")
                        .param("concept", "x".repeat(256)))
                .andExpect(status().isOk())
                .andExpect(view().name("confirm"));

        verify(transactionService, never()).save(anyLong(), any(), any());
    }

    @Test
    void newForm_labelsTheDescriptionAsOptionalWithAnExamplePlaceholder_inSpanishAndItalian() throws Exception {
        String es = mockMvc.perform(get("/transactions/new").with(user(TestUsers.principal(1)))
                        .header("Accept-Language", "es"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String it = mockMvc.perform(get("/transactions/new").with(user(TestUsers.principal(1)))
                        .header("Accept-Language", "it"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        org.assertj.core.api.Assertions.assertThat(es)
                .contains("<label class=\"field-label\" for=\"concept\">Descripción</label>")
                .containsPattern("<input id=\"concept\"[^>]*placeholder=\"Ej.: Supermercado Coop, alquiler, cena con amigos\"")
                .doesNotContain("Concepto/comercio");
        org.assertj.core.api.Assertions.assertThat(it)
                .contains("<label class=\"field-label\" for=\"concept\">Descrizione</label>")
                .containsPattern("<input id=\"concept\"[^>]*placeholder=\"Es.: Supermercato Coop, affitto, cena con amici\"")
                .doesNotContain("Concetto/esercente");
        org.assertj.core.api.Assertions.assertThat(es + it).doesNotContainPattern("<input id=\"concept\"[^>]*required");
    }

    @Test
    void create_rejectsBlankCategory_forExpense_andDoesNotPersist() throws Exception {
        mockMvc.perform(post("/transactions").with(csrf()).with(user(TestUsers.principal(1)))
                        .param("type", "EXPENSE")
                        .param("amount", "25.00")
                        .param("currency", "EUR")
                        .param("date", "2026-06-15")
                        .param("concept", "Mercadona")
                        .param("newCategory", ""))
                .andExpect(status().isOk())
                .andExpect(view().name("confirm"));

        verify(transactionService, never()).save(anyLong(), any(), any());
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
                        .param("newCategory", ""))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString(
                        "La categoría es obligatoria para un gasto.")))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString(
                        "Category is required for an expense"))));
    }

    @Test
    void create_treatsANewCategoryNamedNullAsBlank_andShowsTheCategoryRequiredError() throws Exception {
        mockMvc.perform(post("/transactions").with(csrf()).with(user(TestUsers.principal(1)))
                        .header("Accept-Language", "es")
                        .param("type", "EXPENSE").param("amount", "25.00").param("currency", "EUR")
                        .param("date", "2026-06-15").param("concept", "Mercadona").param("newCategory", " NULL "))
                .andExpect(status().isOk())
                .andExpect(view().name("confirm"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString(
                        "La categoría es obligatoria para un gasto.")))
                .andExpect(content().string(org.hamcrest.Matchers.matchesRegex(
                        "(?s).*<input[^>]*name=\"newCategory\" value=\"\".*")));

        verify(transactionService, never()).save(anyLong(), any(), any());
    }

    @Test
    void create_ignoresANewCategoryNamedNull_andUsesTheSelectedCategory() throws Exception {
        mockMvc.perform(post("/transactions").with(csrf()).with(user(TestUsers.principal(1)))
                        .param("type", "EXPENSE").param("amount", "25.00").param("currency", "EUR")
                        .param("date", "2026-06-15").param("concept", "Mercadona")
                        .param("categoryId", "12").param("newCategory", "null"))
                .andExpect(status().is3xxRedirection());

        verify(transactionService).save(eq(1L), eq(com.misfinanzas.expensetracker.domain.TransactionType.EXPENSE),
                eq(new com.misfinanzas.expensetracker.service.TransactionCommand(new java.math.BigDecimal("25.00"),
                        "EUR", java.time.LocalDate.of(2026, 6, 15), "Mercadona", 12L, "")));
    }

    @Test
    void editForm_returnsCleanNotFound_whenIdDoesNotExist() throws Exception {
        when(transactionService.find(1L, 999L)).thenThrow(new java.util.NoSuchElementException("Transaction not found: 999"));

        mockMvc.perform(get("/transactions/999/edit").with(user(TestUsers.principal(1))))
                .andExpect(status().isNotFound());
    }

    @Test
    void update_returnsCleanNotFound_whenIdDoesNotExist() throws Exception {
        org.mockito.Mockito.doThrow(new java.util.NoSuchElementException("Transaction not found: 999"))
                .when(transactionService).edit(eq(1L), eq(999L), any());

        mockMvc.perform(post("/transactions/999").with(csrf()).with(user(TestUsers.principal(1)))
                        .param("type", "EXPENSE")
                        .param("amount", "25.00")
                        .param("currency", "EUR")
                        .param("date", "2026-06-15")
                        .param("concept", "Mercadona")
                        .param("newCategory", "Supermercado"))
                .andExpect(status().isNotFound());
    }

    @Test
    void delete_returnsCleanNotFound_whenIdDoesNotExist() throws Exception {
        org.mockito.Mockito.doThrow(new java.util.NoSuchElementException("Transaction not found: 999"))
                .when(transactionService).delete(1L, 999L, DeleteScope.ONLY_THIS);

        mockMvc.perform(post("/transactions/999/delete").with(csrf()).with(user(TestUsers.principal(1))))
                .andExpect(status().isNotFound());
    }

    @Test
    void list_rendersEmptyStateMessage_whenNoTransactions() throws Exception {
        when(transactionService.transactionsInPeriod(eq(1L), any(), any())).thenReturn(List.of());

        mockMvc.perform(get("/transactions").with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andExpect(view().name("ledger"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("No hay movimientos en este período.")));
    }

    @Test
    void list_rendersLedgerView_withAllTransactions() throws Exception {
        Transaction transaction = new Transaction(1L, TransactionType.EXPENSE, new BigDecimal("42.50"), "EUR",
                LocalDate.of(2026, 6, 10), "Mercadona", new Category(1L, "Supermercado", "supermercado"));
        when(transactionService.transactionsInPeriod(eq(1L), any(), any())).thenReturn(List.of(transaction));

        mockMvc.perform(get("/transactions").with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andExpect(view().name("ledger"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Mercadona")));
    }

    @Test
    void everyRouteActsOnTheAuthenticatedUsersId() throws Exception {
        Transaction theirs = new Transaction(2L, TransactionType.INCOME, new BigDecimal("5.00"), "EUR",
                LocalDate.of(2026, 6, 1), "Theirs", null);
        when(transactionService.find(2L, 5L)).thenReturn(theirs);
        when(transactionService.transactionsInPeriod(eq(2L), any(), any())).thenReturn(List.of(theirs));

        mockMvc.perform(get("/transactions/5/edit").with(user(TestUsers.principal(2))))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Theirs")));
        mockMvc.perform(get("/transactions").with(user(TestUsers.principal(2)))).andExpect(status().isOk());
        mockMvc.perform(post("/transactions/5/delete").with(csrf()).with(user(TestUsers.principal(2))))
                .andExpect(status().is3xxRedirection());

        verify(transactionService).find(2L, 5L);
        verify(transactionService).delete(2L, 5L, DeleteScope.ONLY_THIS);
        verify(transactionService, never()).find(eq(1L), any());
        verify(transactionService, never()).delete(eq(1L), any(), any());
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder create(String... extra) {
        var request = post("/transactions").with(csrf()).with(user(TestUsers.principal(1)))
                .param("type", "INCOME").param("amount", "10.00").param("currency", "EUR")
                .param("date", "2026-06-10").param("concept", "Salary");
        for (int i = 0; i < extra.length; i += 2) {
            request.param(extra[i], extra[i + 1]);
        }
        return request;
    }

    @Test
    void create_flashesTheFirstTransactionEventOnlyWhenTheUserHadNone() throws Exception {
        when(transactionService.hasTransactions(1L)).thenReturn(false);
        mockMvc.perform(create()).andExpect(status().is3xxRedirection())
                .andExpect(flash().attribute("analyticsEvent", "first-transaction-created"));

        when(transactionService.hasTransactions(1L)).thenReturn(true);
        mockMvc.perform(create()).andExpect(status().is3xxRedirection()).andExpect(flash().attributeCount(0));
    }

    @Test
    void create_withInstallmentsFlashesTheFirstTransactionEventOnceForTheFirstOne() throws Exception {
        when(transactionService.hasTransactions(1L)).thenReturn(false);

        mockMvc.perform(create("installments", "true", "installmentCount", "3"))
                .andExpect(flash().attribute("analyticsEvent", "first-transaction-created"));
        verify(transactionService).saveInstallments(eq(1L), any(), any(), eq(3), any());
    }

    @Test
    void create_withInstallmentsFlashesNothingWhenTheUserAlreadyHadOne() throws Exception {
        when(transactionService.hasTransactions(1L)).thenReturn(true);

        mockMvc.perform(create("installments", "true", "installmentCount", "3"))
                .andExpect(flash().attributeCount(0));
    }

    @Test
    void create_withValidationErrorsFlashesNothing() throws Exception {
        when(transactionService.hasTransactions(1L)).thenReturn(false);

        mockMvc.perform(create().with(r -> {
                    r.setParameter("amount", "");
                    return r;
                })).andExpect(view().name("confirm"))
                .andExpect(flash().attributeCount(0));
    }
}
