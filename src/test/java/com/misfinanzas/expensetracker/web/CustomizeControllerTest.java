package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.service.DefaultCurrencyService;
import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.domain.CategoryBudget;
import com.misfinanzas.expensetracker.service.BudgetService;
import com.misfinanzas.expensetracker.service.CategoryService;
import com.misfinanzas.expensetracker.service.CategoryService.CategoryOverview;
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
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

@WebMvcTest(CustomizeController.class)
@ImportAutoConfiguration(MessageSourceAutoConfiguration.class)
@Import({PinnedClockConfig.class, ViewerCurrencyResolver.class})
class CustomizeControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private DefaultCurrencyService currencyPreference;

    @MockitoBean
    private CategoryService categoryService;

    @MockitoBean
    private BudgetService budgetService;

    /** The month the pinned test clock is in. */
    private static final YearMonth OCTOBER = PinnedClockConfig.CURRENT_MONTH;
    private static final YearMonth NOVEMBER = OCTOBER.plusMonths(1);

    private static Category category(long id, String name, int slot) {
        Category category = new Category(1L, name, name.toLowerCase(java.util.Locale.ROOT), slot);
        ReflectionTestUtils.setField(category, "id", id);
        return category;
    }

    private void twoCategoriesWithAnEuroBudgetOnOcio() {
        Category ocio = category(3, "Ocio", 5);
        when(categoryService.overview(1L)).thenReturn(List.of(
                new CategoryOverview(ocio, 4, true),
                new CategoryOverview(category(4, "Ropa", 2), 0, false)));
        when(budgetService.limitsInForce(1L, "EUR", OCTOBER)).thenReturn(Map.of(3L, new BigDecimal("150.00")));
    }

    private String page(String url) throws Exception {
        return mockMvc.perform(get(url).with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andExpect(view().name("customize"))
                .andReturn().getResponse().getContentAsString();
    }

    @Test
    void eachCategoryRowShowsItsSwatchNameCountAndEditableBudget() throws Exception {
        twoCategoriesWithAnEuroBudgetOnOcio();

        String html = page("/customize");

        assertThat(html).contains("<h1 class=\"page-title\">Personalizar</h1>")
                .contains("class=\"category-swatch cat-swatch-5\"", "class=\"category-swatch cat-swatch-2\"")
                .contains("Ocio", "4 movimientos", "Ropa", "Sin movimientos");
        assertThat(html).as("the budgets are inputs of one form, rendered inside each row")
                .containsPattern("name=\"limits\\[3\\]\"[^>]*value=\"150.00\"")
                .containsPattern("<input[^>]+form=\"budgets-form\"[^>]+name=\"limits\\[3\\]\"")
                .containsPattern("<input[^>]+form=\"budgets-form\"[^>]+name=\"limits\\[4\\]\"")
                .doesNotContainPattern("name=\"limits\\[4\\]\"[^>]*value=\"[^\"]")
                .containsPattern("<form id=\"budgets-form\"[^>]+action=\"/customize/budgets\"\\s+method=\"post\"")
                .containsPattern("type=\"hidden\" name=\"currency\" value=\"EUR\"")
                .contains("Guardar presupuestos");
        assertThat(html).doesNotContain(" style=\"").doesNotContainPattern("\\son[a-z]+=\"");
    }

    @Test
    void theRowActionsReuseTheCategoryEndpoints() throws Exception {
        twoCategoriesWithAnEuroBudgetOnOcio();

        String html = page("/customize");

        assertThat(html.indexOf("Guardá los presupuestos antes de cambiar de moneda o editar una categoría."))
                .as("the save-first hint sits above the budget inputs")
                .isPositive().isLessThan(html.indexOf("name=\"limits[3]\""));
        assertThat(html).as("the add-the-defaults button is gone; new accounts get them at sign-in")
                .doesNotContain("/categories/defaults", "predeterminadas");
        String row = html.substring(html.indexOf("category-swatch cat-swatch-5"));
        row = row.substring(0, row.indexOf("</li>"));
        assertThat(row).as("row actions are tucked into a per-row disclosure")
                .contains("<details class=\"category-actions\">")
                .contains("action=\"/categories/3/rename\"", "action=\"/categories/3/color\"",
                        "action=\"/categories/3/merge\"")
                .contains("data-confirm=\"¿Unir «Ocio» con la categoría elegida?")
                .doesNotContain("action=\"/categories/3/delete\"");
        assertThat(html).contains("action=\"/categories/4/delete\"")
                .containsPattern("<form[^>]+action=\"/categories\"\\s+method=\"post\"")
                .contains("+ Nueva categoría")
                .contains("name=\"_csrf\"");
    }

    @Test
    void theRowActionFormsAreNotNestedInTheBudgetsForm() throws Exception {
        twoCategoriesWithAnEuroBudgetOnOcio();

        String html = page("/customize");

        String budgetsForm = html.substring(html.indexOf("<form id=\"budgets-form\"") + 1);
        budgetsForm = budgetsForm.substring(0, budgetsForm.indexOf("</form>"));
        assertThat(budgetsForm).doesNotContain("<form ", "limits[");
    }

    @Test
    void theCurrencyCanBeChosen_andOtherBudgetCurrenciesAreLinked() throws Exception {
        Category ocio = category(3, "Ocio", 5);
        when(categoryService.overview(1L)).thenReturn(List.of(new CategoryOverview(ocio, 1, true)));
        when(budgetService.limitsInForce(1L, "USD", OCTOBER)).thenReturn(Map.of(3L, new BigDecimal("40.00")));
        when(budgetService.findAll(1L)).thenReturn(List.of(
                new CategoryBudget(1L, ocio, "EUR", CategoryBudget.FROM_THE_BEGINNING, new BigDecimal("150.00")),
                new CategoryBudget(1L, ocio, "EUR", NOVEMBER.atDay(1), null),
                new CategoryBudget(1L, ocio, "USD", CategoryBudget.FROM_THE_BEGINNING, new BigDecimal("40.00"))));

        String usd = page("/customize?currency=usd");
        assertThat(usd).containsPattern("name=\"limits\\[3\\]\"[^>]*value=\"40.00\"")
                .contains("type=\"hidden\" name=\"currency\" value=\"USD\"")
                .contains("Presupuesto mensual (USD)")
                .contains("href=\"/customize?currency=EUR&amp;month=2026-10\"");
        assertThat(usd.split("customize\\?currency=EUR", -1)).as("one link per other currency").hasSize(2);

        String invalid = page("/customize?currency=euro");
        assertThat(invalid).contains("type=\"hidden\" name=\"currency\" value=\"EUR\"");
    }

    @Test
    void theHeadingIsItalianForAnItalianBrowser() throws Exception {
        String html = mockMvc.perform(get("/customize").with(user(TestUsers.principal(1)))
                        .header("Accept-Language", "it"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(html).contains("<h1 class=\"page-title\">Personalizza</h1>");
    }

    // ---- the month being edited -----------------------------------------------------------

    @Test
    void theMonthDefaultsToTheCurrentOneAndOffersPreviousAndNextLinksKeepingTheCurrency() throws Exception {
        twoCategoriesWithAnEuroBudgetOnOcio();

        String html = page("/customize");

        assertThat(html).contains("octubre 2026")
                .contains("href=\"/customize?month=2026-09&amp;currency=EUR\"")
                .contains("href=\"/customize?month=2026-11&amp;currency=EUR\"")
                .contains("Vale desde octubre 2026 hasta que lo cambies. Los meses anteriores no se tocan.")
                .containsPattern("type=\"hidden\" name=\"month\" value=\"2026-10\"");
        verify(budgetService).limitsInForce(1L, "EUR", OCTOBER);
    }

    @Test
    void aGivenMonthPrefillsTheLimitsInForceThenAndIsKeptByTheCurrencySwitch() throws Exception {
        Category ocio = category(3, "Ocio", 5);
        when(categoryService.overview(1L)).thenReturn(List.of(new CategoryOverview(ocio, 1, true)));
        when(budgetService.limitsInForce(1L, "USD", NOVEMBER)).thenReturn(Map.of(3L, new BigDecimal("90.00")));

        String html = page("/customize?month=2026-11&currency=USD");

        assertThat(html).containsPattern("name=\"limits\\[3\\]\"[^>]*value=\"90.00\"")
                .contains("noviembre 2026")
                .containsPattern("type=\"hidden\" name=\"month\" value=\"2026-11\"")
                .contains("href=\"/customize?month=2026-10&amp;currency=USD\"")
                .contains("href=\"/customize?month=2026-12&amp;currency=USD\"");
        assertThat(html).as("the currency switch form keeps the month")
                .containsPattern("<form[^>]+action=\"/customize\"[^>]+method=\"get\">\\s*"
                        + "<input type=\"hidden\" name=\"month\" value=\"2026-11\"");
    }

    @Test
    void theMonthIsBoundedToTenYearsBackAndTwoAhead_andTheLinksDisappearAtTheEdges() throws Exception {
        twoCategoriesWithAnEuroBudgetOnOcio();

        assertThat(page("/customize?month=2016-10")).contains("octubre 2016")
                .doesNotContain("month=2016-09").contains("month=2016-11");
        assertThat(page("/customize?month=2028-10")).contains("octubre 2028")
                .doesNotContain("month=2028-11").contains("month=2028-09");
        assertThat(page("/customize?month=2016-09")).as("one month too far back").contains("octubre 2026");
        assertThat(page("/customize?month=2028-11")).as("one month too far ahead").contains("octubre 2026");
    }

    @Test
    void aMalformedOrOutOfRangeMonthFallsBackToTheCurrentOne() throws Exception {
        twoCategoriesWithAnEuroBudgetOnOcio();

        for (String bad : new String[] {"nope", "2026-13", "2026-1", "99999-01", "1500-01", "", "2026-10-01"}) {
            assertThat(page("/customize?month=" + bad)).as(bad)
                    .contains("octubre 2026")
                    .containsPattern("type=\"hidden\" name=\"month\" value=\"2026-10\"");
        }
    }

    // ---- saving the budgets ---------------------------------------------------------------

    @Test
    void theBudgetsAreSavedFromThePostedMonth_andTheRedirectKeepsMonthAndCurrency() throws Exception {
        mockMvc.perform(post("/customize/budgets").with(csrf()).with(user(TestUsers.principal(1)))
                        .param("currency", "USD").param("month", "2026-11").param("limits[3]", "10.50"))
                .andExpect(redirectedUrl("/customize?month=2026-11&currency=USD"));

        Map<Long, BigDecimal> expected = new HashMap<>();
        expected.put(3L, new BigDecimal("10.50"));
        verify(budgetService).saveMonthlyLimits(1L, "USD", NOVEMBER, expected);
    }

    @Test
    void aRejectedFormAlsoReturnsToTheMonthBeingEdited() throws Exception {
        mockMvc.perform(post("/customize/budgets").with(csrf()).with(user(TestUsers.principal(1)))
                        .param("currency", "EUR").param("month", "2026-11").param("limits[3]", "-1"))
                .andExpect(redirectedUrl("/customize?month=2026-11"))
                .andExpect(flash().attribute("error", "budgets.limitInvalid"));
    }

    @Test
    void theLimitsOfTheWindowAreAcceptedWhenPosted() throws Exception {
        for (String edge : new String[] {"2016-10", "2028-10"}) {
            mockMvc.perform(post("/customize/budgets").with(csrf()).with(user(TestUsers.principal(1)))
                            .param("currency", "EUR").param("month", edge).param("limits[3]", "10"))
                    .andExpect(redirectedUrl("/customize?month=" + edge))
                    .andExpect(flash().attribute("notice", "customize.budgetsSaved"));
        }
    }

    @Test
    void aFailedPostKeepsWhicheverOfMonthAndCurrencyWasValid() throws Exception {
        mockMvc.perform(post("/customize/budgets").with(csrf()).with(user(TestUsers.principal(1)))
                        .param("currency", "USD").param("month", "nope").param("limits[3]", "10"))
                .andExpect(redirectedUrl("/customize?currency=USD"))
                .andExpect(flash().attribute("error", "customize.monthInvalid"));
        mockMvc.perform(post("/customize/budgets").with(csrf()).with(user(TestUsers.principal(1)))
                        .param("currency", "EURO").param("month", "2026-11").param("limits[3]", "10"))
                .andExpect(redirectedUrl("/customize?month=2026-11"))
                .andExpect(flash().attribute("error", "customize.currencyInvalid"));
        mockMvc.perform(post("/customize/budgets").with(csrf()).with(user(TestUsers.principal(1)))
                        .param("currency", "EURO").param("month", "nope").param("limits[3]", "10"))
                .andExpect(redirectedUrl("/customize"));
    }

    @Test
    void aMalformedPostedMonthSavesNothing() throws Exception {
        for (String bad : new String[] {"nope", "2026-13", "1500-01", "2026-11-05", "2016-09", "2028-11"}) {
            mockMvc.perform(post("/customize/budgets").with(csrf()).with(user(TestUsers.principal(1)))
                            .param("currency", "EUR").param("month", bad).param("limits[3]", "10"))
                    .andExpect(redirectedUrl("/customize"))
                    .andExpect(flash().attribute("error", "customize.monthInvalid"));
        }
        verify(budgetService, never()).saveMonthlyLimits(anyLong(), anyString(), any(YearMonth.class), anyMap());
    }

    @Test
    void theBudgetsAreSavedInOneSubmit_andAnEmptyOneMeansNoBudget() throws Exception {
        mockMvc.perform(post("/customize/budgets").with(csrf()).with(user(TestUsers.principal(2)))
                        .param("currency", " eur ").param("limits[3]", "200").param("limits[4]", " "))
                .andExpect(redirectedUrl("/customize?month=2026-10"))
                .andExpect(flash().attribute("notice", "customize.budgetsSaved"))
                .andExpect(flash().attribute("noticeArg", "EUR"));

        Map<Long, BigDecimal> expected = new HashMap<>();
        expected.put(3L, new BigDecimal("200"));
        expected.put(4L, null);
        verify(budgetService).saveMonthlyLimits(2L, "EUR", OCTOBER, expected);
    }

    @Test
    void anotherCurrencyReturnsToThatCurrency() throws Exception {
        mockMvc.perform(post("/customize/budgets").with(csrf()).with(user(TestUsers.principal(1)))
                        .param("currency", "USD").param("limits[3]", "10.50"))
                .andExpect(redirectedUrl("/customize?month=2026-10&currency=USD"));
    }

    @Test
    void anInvalidLimitSavesNothing_andRedirectsWithWhatWasTyped() throws Exception {
        for (String bad : new String[] {"-5", "0", "1.999", "abc"}) {
            MvcResult result = mockMvc.perform(post("/customize/budgets").with(csrf())
                            .with(user(TestUsers.principal(1)))
                            .param("currency", "EUR").param("limits[3]", "75").param("limits[4]", bad))
                    .andExpect(redirectedUrl("/customize?month=2026-10"))
                    .andExpect(flash().attribute("error", "budgets.limitInvalid"))
                    .andExpect(flash().attribute("invalidLimits", Set.of(4L)))
                    .andReturn();
            @SuppressWarnings("unchecked") Map<Object, Object> typed = (Map<Object, Object>) result.getFlashMap().get("limits");
            assertThat(typed).as(bad).containsEntry(3L, "75").containsEntry(4L, bad);
        }
        verify(budgetService, never()).saveMonthlyLimits(anyLong(), anyString(), any(YearMonth.class), anyMap());
    }

    @Test
    void anInvalidLimitInAnotherCurrencyReturnsToThatCurrency() throws Exception {
        mockMvc.perform(post("/customize/budgets").with(csrf()).with(user(TestUsers.principal(1)))
                        .param("currency", "USD").param("limits[3]", "-1"))
                .andExpect(redirectedUrl("/customize?month=2026-10&currency=USD"))
                .andExpect(flash().attribute("error", "budgets.limitInvalid"));
    }

    @Test
    void theFlashedRejectionShowsWhatWasTypedAndMarksTheRow() throws Exception {
        twoCategoriesWithAnEuroBudgetOnOcio();
        Map<Long, String> typed = new HashMap<>();
        typed.put(3L, "75");
        typed.put(4L, "1.999");

        String html = mockMvc.perform(get("/customize").with(user(TestUsers.principal(1)))
                        .flashAttr("limits", typed).flashAttr("invalidLimits", Set.of(4L))
                        .flashAttr("error", "budgets.limitInvalid"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(html).containsPattern("name=\"limits\\[3\\]\"[^>]*value=\"75\"")
                .containsPattern("name=\"limits\\[4\\]\"[^>]*value=\"1.999\"")
                .containsPattern("<div class=\"category-budget has-error\">")
                .contains("role=\"alert\">El límite debe ser un importe positivo con hasta 2 decimales.");
        verify(budgetService, never()).limitsInForce(anyLong(), anyString(), any(YearMonth.class));
    }

    @Test
    void anInvalidCurrencySavesNothing() throws Exception {
        mockMvc.perform(post("/customize/budgets").with(csrf()).with(user(TestUsers.principal(1)))
                        .param("currency", "EURO").param("limits[3]", "10"))
                .andExpect(redirectedUrl("/customize?month=2026-10"))
                .andExpect(flash().attribute("error", "customize.currencyInvalid"));

        verify(budgetService, never()).saveMonthlyLimits(anyLong(), anyString(), any(YearMonth.class), anyMap());
    }

    @Test
    void aCategoryThatIsNotTheUsersIsA404() throws Exception {
        doThrow(new NoSuchElementException("Category not found: 99"))
                .when(budgetService).saveMonthlyLimits(any(Long.class), any(), any(), any());

        mockMvc.perform(post("/customize/budgets").with(csrf()).with(user(TestUsers.principal(1)))
                        .param("currency", "EUR").param("limits[99]", "10"))
                .andExpect(status().isNotFound());
    }

    @Test
    void savingNeedsACsrfToken() throws Exception {
        mockMvc.perform(post("/customize/budgets").with(user(TestUsers.principal(1)))
                        .param("currency", "EUR").param("limits[3]", "10"))
                .andExpect(status().isForbidden());
        verify(budgetService, never()).saveMonthlyLimits(anyLong(), anyString(), any(YearMonth.class), anyMap());
    }

    @Test
    void theFlashedConfirmationNamesTheCurrency() throws Exception {
        String html = mockMvc.perform(get("/customize").with(user(TestUsers.principal(1)))
                        .flashAttr("notice", "customize.budgetsSaved").flashAttr("noticeArg", "EUR"))
                .andReturn().getResponse().getContentAsString();
        String italian = mockMvc.perform(get("/customize").with(user(TestUsers.principal(1)))
                        .header("Accept-Language", "it")
                        .flashAttr("error", "customize.currencyInvalid"))
                .andReturn().getResponse().getContentAsString();

        assertThat(html).contains("Presupuestos en EUR guardados.");
        assertThat(italian).contains("La valuta deve essere un codice di 3 lettere");
    }

    // ---- category management, moved here from the old Categories page ----------------------

    private static Category category(long id, String name) {
        Category category = new Category(1L, name, name.toLowerCase(java.util.Locale.ROOT));
        ReflectionTestUtils.setField(category, "id", id);
        return category;
    }

    @Test
    void thePageListsEachCategoryWithItsActions() throws Exception {
        when(categoryService.overview(1L)).thenReturn(List.of(
                new CategoryOverview(category(3, "Ocio"), 4, true),
                new CategoryOverview(category(4, "Ropa"), 0, false)));

        String html = mockMvc.perform(get("/customize").with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andExpect(view().name("customize"))
                .andReturn().getResponse().getContentAsString();

        assertThat(html)
                .contains("Ocio", "4 movimientos", "Ropa", "Sin movimientos")
                .contains("action=\"/categories\"")
                .contains("action=\"/categories/3/rename\"", "action=\"/categories/4/rename\"")
                .contains("action=\"/categories/3/merge\"", "action=\"/categories/4/merge\"")
                .contains("name=\"_csrf\"");
        assertThat(html).as("only an unused category can be deleted")
                .contains("action=\"/categories/4/delete\"")
                .doesNotContain("action=\"/categories/3/delete\"")
                .contains("Para eliminarla, primero unila con otra categoría.");
        String mergeOcio = html.substring(html.indexOf("action=\"/categories/3/merge\""));
        mergeOcio = mergeOcio.substring(0, mergeOcio.indexOf("</form>"));
        assertThat(mergeOcio).as("the merge target list offers the other categories only")
                .contains("<option value=\"4\">Ropa</option>")
                .doesNotContain("<option value=\"3\"");
        assertThat(html).as("the merge confirmation states the budget rule")
                .contains("se conserva el de la categoría elegida y se elimina el de «Ocio»");
    }

    @Test
    void eachCategoryShowsItsSwatchAndAPickerOfTheTwelveColours() throws Exception {
        Category ocio = new Category(1L, "Ocio", "ocio", 5);
        ReflectionTestUtils.setField(ocio, "id", 3L);
        when(categoryService.overview(1L)).thenReturn(List.of(new CategoryOverview(ocio, 0, false)));

        String html = mockMvc.perform(get("/customize").with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(html).contains("class=\"category-swatch cat-swatch-5\"")
                .contains("action=\"/categories/3/color\"");
        String picker = html.substring(html.indexOf("action=\"/categories/3/color\""));
        picker = picker.substring(0, picker.indexOf("</form>"));
        for (int slot = 1; slot <= 12; slot++) {
            assertThat(picker).contains("value=\"" + slot + "\"").contains("cat-swatch-" + slot);
        }
        assertThat(picker).containsPattern("type=\"radio\" name=\"slot\" value=\"5\"[^>]*checked")
                .doesNotContainPattern("value=\"4\"[^>]*checked");
        assertThat(html).doesNotContain(" style=\"");
    }

    @Test
    void theOnlyCategoryCannotBeMergedIntoAnything() throws Exception {
        when(categoryService.overview(1L)).thenReturn(List.of(new CategoryOverview(category(3, "Ocio"), 1, false)));

        mockMvc.perform(get("/customize").with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andExpect(content().string(not(containsString("action=\"/categories/3/merge\""))));
    }

    @Test
    void anEmptyListShowsAnEmptyState() throws Exception {
        mockMvc.perform(get("/customize").with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Todavía no tenés categorías.")));
    }

    @Test
    void aFlashedRejectionIsShownWithItsArgument() throws Exception {
        mockMvc.perform(get("/customize").with(user(TestUsers.principal(1)))
                        .flashAttr("error", "categories.rename.conflict").flashAttr("errorArg", "Restaurantes"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString(
                        "Ya existe la categoría «Restaurantes». Si querés juntarlas, usá «Unir».")));
    }
}
