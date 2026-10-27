package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.service.DefaultCurrencyService;
import com.misfinanzas.expensetracker.support.TestUsers;
import com.misfinanzas.expensetracker.service.TransactionService;
import com.misfinanzas.expensetracker.support.PinnedClockConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.context.MessageSourceAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.List;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

@WebMvcTest(DashboardController.class)
@ImportAutoConfiguration(MessageSourceAutoConfiguration.class)
@Import({PinnedClockConfig.class, ToneCopy.class, CookieTonePreferenceResolver.class, ViewerCurrencyResolver.class})
class DashboardControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private DefaultCurrencyService currencyPreference;

    @MockitoBean
    private TransactionService transactionService;

    @MockitoBean
    private com.misfinanzas.expensetracker.service.InsightsService insightsService;

    @MockitoBean
    private com.misfinanzas.expensetracker.service.AdminResetNoticeService resetNotice;

    /** A period without expenses unless a test stubs its own figures. */
    @BeforeEach
    void noExpensesByDefault() {
        when(transactionService.spending(anyLong(), any(), any(), any())).thenReturn(spending(List.of()));
    }

    @Test
    void dashboard_defaultsToCurrentCalendarMonth_whenNoPeriodGiven() throws Exception {
        YearMonth currentMonth = PinnedClockConfig.CURRENT_MONTH;
        LocalDate from = currentMonth.atDay(1);
        LocalDate to = currentMonth.atEndOfMonth();
        when(transactionService.currenciesInPeriod(1L, from, to)).thenReturn(List.of("EUR"));
        when(transactionService.incomeTotal(1L, from, to, "EUR")).thenReturn(new BigDecimal("1500.00"));
        when(transactionService.expenseTotal(1L, from, to, "EUR")).thenReturn(new BigDecimal("300.00"));
        when(transactionService.spending(1L, from, to, "EUR")).thenReturn(spending(List.of(
                new TransactionService.CategoryBreakdown("Supermercado", new BigDecimal("300.00"),
                        new BigDecimal("100.00"), 7))));

        mockMvc.perform(get("/dashboard").with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andExpect(view().name("dashboard"))
                .andExpect(model().attribute("selectedCurrency", "EUR"))
                .andExpect(model().attribute("incomeTotal", new BigDecimal("1500.00")))
                .andExpect(model().attribute("expenseTotal", new BigDecimal("300.00")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Supermercado")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("&quot;colorSlot&quot;:7")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString(
                        "<span class=\"swatch cat-swatch-7\" aria-hidden=\"true\"></span>")));
    }

    @Test
    void dashboard_showsTheFixedAndVariableSplitUnderTheBreakdown() throws Exception {
        LocalDate from = LocalDate.of(2026, 6, 1);
        LocalDate to = LocalDate.of(2026, 6, 30);
        when(transactionService.currenciesInPeriod(1L, from, to)).thenReturn(List.of("EUR"));
        when(transactionService.incomeTotal(1L, from, to, "EUR")).thenReturn(BigDecimal.ZERO);
        when(transactionService.expenseTotal(1L, from, to, "EUR")).thenReturn(new BigDecimal("400.00"));
        when(transactionService.spending(1L, from, to, "EUR")).thenReturn(new TransactionService.Spending(
                tenCategories().subList(0, 2), new TransactionService.KindSplit(new BigDecimal("300.00"),
                        new BigDecimal("100.00"), new BigDecimal("75.00"), new BigDecimal("25.00"))));

        String html = mockMvc.perform(get("/dashboard").with(user(TestUsers.principal(1))).param("period", "2026-06")
                        .header("Accept-Language", "it"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        String split = html.substring(html.indexOf("<ul class=\"legend legend-plain kind-split\">"));
        split = split.substring(0, split.indexOf("</ul>"));
        assertThat(split).contains("Spese fisse").containsPattern("300[.,]00 EUR · 75.00%")
                .contains("Spese variabili").containsPattern("100[.,]00 EUR · 25.00%");
        verify(transactionService, times(1)).spending(1L, from, to, "EUR");
        verify(transactionService, never()).categoryBreakdown(anyLong(), any(), any(), any());
    }

    /** The service's dashboard figures for {@code categories}, with an empty fixed/variable split. */
    private static TransactionService.Spending spending(List<TransactionService.CategoryBreakdown> categories) {
        return new TransactionService.Spending(categories, TransactionService.KindSplit.NONE);
    }

    /** Ten categories (C1 largest) whose percentages add up to 100. */
    private static List<TransactionService.CategoryBreakdown> tenCategories() {
        List<TransactionService.CategoryBreakdown> rows = new java.util.ArrayList<>();
        String[] percentages = {"19.00", "17.00", "15.00", "13.00", "11.00", "9.00", "7.00", "5.00", "3.00", "1.00"};
        for (int i = 0; i < 10; i++) {
            rows.add(new TransactionService.CategoryBreakdown("C" + (i + 1), new BigDecimal(percentages[i]),
                    new BigDecimal(percentages[i]), i + 1));
        }
        return rows;
    }

    @Test
    void dashboard_groupsAllButTheSevenLargestCategoriesIntoOthers_inTheChartAndTheLegend() throws Exception {
        LocalDate from = LocalDate.of(2026, 6, 1);
        LocalDate to = LocalDate.of(2026, 6, 30);
        when(transactionService.currenciesInPeriod(1L, from, to)).thenReturn(List.of("EUR"));
        when(transactionService.incomeTotal(1L, from, to, "EUR")).thenReturn(BigDecimal.ZERO);
        when(transactionService.expenseTotal(1L, from, to, "EUR")).thenReturn(new BigDecimal("100.00"));
        when(transactionService.spending(1L, from, to, "EUR")).thenReturn(spending(tenCategories()));

        String html = mockMvc.perform(get("/dashboard").with(user(TestUsers.principal(1))).param("period", "2026-06")
                        .header("Accept-Language", "it"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        String json = org.springframework.web.util.HtmlUtils.htmlUnescape(
                html.replaceAll("(?s).*data-breakdown=\"([^\"]*)\".*", "$1"));
        com.fasterxml.jackson.databind.JsonNode slices = new com.fasterxml.jackson.databind.ObjectMapper().readTree(json);
        assertThat(slices).hasSize(8);
        assertThat(slices.get(6).path("categoryName").asText()).isEqualTo("C7");
        assertThat(slices.get(6).path("colorSlot").asInt()).isEqualTo(7);
        assertThat(slices.get(7).path("categoryName").asText()).isEqualTo("Altro");
        assertThat(slices.get(7).path("other").asBoolean()).isTrue();
        assertThat(slices.get(7).path("percentage").decimalValue()).isEqualByComparingTo("9.00");

        String legend = html.substring(html.indexOf("<ul class=\"legend\">"));
        legend = legend.substring(0, legend.indexOf("</ul>"));
        assertThat(legend.split("<li>", -1)).as("seven categories and Others").hasSize(9);
        assertThat(legend).contains("cat-swatch-7").contains("cat-swatch-other").doesNotContain("cat-swatch-8")
                .contains("Altro").contains("9.00%");

        String all = html.substring(html.indexOf("<details class=\"breakdown-all\""));
        all = all.substring(0, all.indexOf("</details>"));
        assertThat(all).contains("Vedi tutte").contains("C8").contains("C10").contains("1.00%")
                .doesNotContain("swatch");
    }

    @Test
    void dashboard_withoutGroupingHasNoSeeAllList() throws Exception {
        LocalDate from = LocalDate.of(2026, 6, 1);
        LocalDate to = LocalDate.of(2026, 6, 30);
        when(transactionService.currenciesInPeriod(1L, from, to)).thenReturn(List.of("EUR"));
        when(transactionService.incomeTotal(1L, from, to, "EUR")).thenReturn(BigDecimal.ZERO);
        when(transactionService.expenseTotal(1L, from, to, "EUR")).thenReturn(new BigDecimal("100.00"));
        when(transactionService.spending(1L, from, to, "EUR")).thenReturn(spending(tenCategories().subList(0, 2)));

        mockMvc.perform(get("/dashboard").with(user(TestUsers.principal(1))).param("period", "2026-06"))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString("breakdown-all"))))
                .andExpect(content().string(org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString("cat-swatch-other"))));
    }

    @Test
    void dashboard_usesExplicitPeriodParam_whenGiven() throws Exception {
        LocalDate from = LocalDate.of(2026, 6, 1);
        LocalDate to = LocalDate.of(2026, 6, 30);
        when(transactionService.currenciesInPeriod(1L, from, to)).thenReturn(List.of("EUR"));
        when(transactionService.incomeTotal(1L, from, to, "EUR")).thenReturn(BigDecimal.ZERO);
        when(transactionService.expenseTotal(1L, from, to, "EUR")).thenReturn(new BigDecimal("42.00"));
        when(transactionService.spending(1L, from, to, "EUR")).thenReturn(spending(List.of()));

        mockMvc.perform(get("/dashboard").with(user(TestUsers.principal(1))).param("period", "2026-06"))
                .andExpect(status().isOk())
                .andExpect(model().attribute("expenseTotal", new BigDecimal("42.00")));
    }

    @Test
    void dashboard_scopesTotalsToRequestedCurrency_andLinksOtherCurrenciesPreservingPeriod() throws Exception {
        LocalDate from = LocalDate.of(2026, 6, 1);
        LocalDate to = LocalDate.of(2026, 6, 30);
        when(transactionService.currenciesInPeriod(1L, from, to)).thenReturn(List.of("EUR", "USD"));
        when(transactionService.incomeTotal(1L, from, to, "USD")).thenReturn(new BigDecimal("900.00"));
        when(transactionService.expenseTotal(1L, from, to, "USD")).thenReturn(new BigDecimal("70.00"));
        when(transactionService.spending(1L, from, to, "USD")).thenReturn(spending(List.of()));

        mockMvc.perform(get("/dashboard").with(user(TestUsers.principal(1))).param("period", "2026-06").param("currency", " usd "))
                .andExpect(status().isOk())
                .andExpect(model().attribute("selectedCurrency", "USD"))
                .andExpect(model().attribute("currencies", List.of("EUR", "USD")))
                .andExpect(model().attribute("incomeTotal", new BigDecimal("900.00")))
                .andExpect(model().attribute("expenseTotal", new BigDecimal("70.00")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString(
                        "/dashboard?period=2026-06&amp;currency=EUR")));
    }

    @Test
    void dashboard_defaultsToMostUsedCurrency_whenPeriodHasNoEurRows() throws Exception {
        LocalDate from = LocalDate.of(2026, 6, 1);
        LocalDate to = LocalDate.of(2026, 6, 30);
        when(transactionService.currenciesInPeriod(1L, from, to)).thenReturn(List.of("USD", "GBP"));
        when(transactionService.incomeTotal(1L, from, to, "USD")).thenReturn(BigDecimal.ZERO);
        when(transactionService.expenseTotal(1L, from, to, "USD")).thenReturn(new BigDecimal("70.00"));
        when(transactionService.spending(1L, from, to, "USD")).thenReturn(spending(List.of()));

        mockMvc.perform(get("/dashboard").with(user(TestUsers.principal(1))).param("period", "2026-06"))
                .andExpect(status().isOk())
                .andExpect(model().attribute("selectedCurrency", "USD"))
                .andExpect(model().attribute("expenseTotal", new BigDecimal("70.00")));
    }

    @Test
    void resolveCurrency_appliesDefaultsAndIgnoresMalformedParam() {
        assertThat(DashboardController.resolveCurrency(null, List.of(), "EUR")).isEqualTo("EUR");
        assertThat(DashboardController.resolveCurrency(null, List.of("USD", "EUR"), "EUR")).isEqualTo("EUR");
        assertThat(DashboardController.resolveCurrency(null, List.of("USD", "GBP"), "EUR")).isEqualTo("USD");
        assertThat(DashboardController.resolveCurrency("eurx", List.of("GBP"), "EUR")).isEqualTo("GBP");
        assertThat(DashboardController.resolveCurrency("chf", List.of(), "EUR")).isEqualTo("CHF");
        assertThat(DashboardController.resolveCurrency("usd", List.of("GBP", "USD"), "EUR")).isEqualTo("USD");
    }

    @Test
    void resolveCurrency_fallsBackToTheUsersDefaultCurrency() {
        assertThat(DashboardController.resolveCurrency(null, List.of(), "ARS")).isEqualTo("ARS");
        assertThat(DashboardController.resolveCurrency(null, List.of("EUR", "ARS"), "ARS")).isEqualTo("ARS");
        assertThat(DashboardController.resolveCurrency(null, List.of("EUR", "USD"), "ARS")).isEqualTo("EUR");
        assertThat(DashboardController.resolveCurrency("USD", List.of("ARS"), "ARS")).isEqualTo("ARS");
    }

    @Test
    void dashboard_emptyMonthShowsTheDefaultCurrencyOfAnArgentineBrowser() throws Exception {
        when(transactionService.currenciesInPeriod(eq(1L), any(), any())).thenReturn(List.of());

        mockMvc.perform(get("/dashboard").with(user(TestUsers.principal(1)))
                        .cookie(new jakarta.servlet.http.Cookie("tz", "America/Argentina/Buenos_Aires")))
                .andExpect(status().isOk())
                .andExpect(model().attribute("selectedCurrency", "ARS"));
        verify(transactionService).expenseTotal(eq(1L), any(), any(), eq("ARS"));
    }

    @Test
    void dashboard_emptyMonthShowsTheStoredPreferenceOverTheTimeZone() throws Exception {
        when(transactionService.currenciesInPeriod(eq(1L), any(), any())).thenReturn(List.of());
        when(currencyPreference.preference(1L)).thenReturn(java.util.Optional.of("USD"));

        mockMvc.perform(get("/dashboard").with(user(TestUsers.principal(1)))
                        .cookie(new jakarta.servlet.http.Cookie("tz", "America/Argentina/Buenos_Aires")))
                .andExpect(status().isOk())
                .andExpect(model().attribute("selectedCurrency", "USD"));
    }

    @Test
    void resolveCurrency_ignoresRequestedCurrencyNotUsedInPeriod() {
        // e.g. hidden input carries USD from a previous month into an EUR-only month
        assertThat(DashboardController.resolveCurrency("USD", List.of("EUR"), "EUR")).isEqualTo("EUR");
        assertThat(DashboardController.resolveCurrency("USD", List.of("GBP", "CHF"), "EUR")).isEqualTo("GBP");
    }

    @Test
    void dashboard_showsNoExpensesMessage_whenBreakdownIsEmpty() throws Exception {
        when(transactionService.currenciesInPeriod(eq(1L), any(), any())).thenReturn(List.of());
        when(transactionService.incomeTotal(eq(1L), any(), any(), any())).thenReturn(BigDecimal.ZERO);
        when(transactionService.expenseTotal(eq(1L), any(), any(), any())).thenReturn(BigDecimal.ZERO);
        when(transactionService.spending(eq(1L), any(), any(), any())).thenReturn(spending(List.of()));

        mockMvc.perform(get("/dashboard").with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("No hay gastos en este período.")));
    }

    @Test
    void dashboard_exposesBalanceAndAdjacentPeriodLinks() throws Exception {
        LocalDate from = LocalDate.of(2026, 1, 1);
        LocalDate to = LocalDate.of(2026, 1, 31);
        when(transactionService.currenciesInPeriod(1L, from, to)).thenReturn(List.of("USD"));
        when(transactionService.incomeTotal(1L, from, to, "USD")).thenReturn(new BigDecimal("900.00"));
        when(transactionService.expenseTotal(1L, from, to, "USD")).thenReturn(new BigDecimal("1070.50"));
        when(transactionService.spending(1L, from, to, "USD")).thenReturn(spending(List.of()));

        mockMvc.perform(get("/dashboard").with(user(TestUsers.principal(1))).param("period", "2026-01").param("currency", "USD"))
                .andExpect(status().isOk())
                .andExpect(model().attribute("balance", new BigDecimal("-170.50")))
                .andExpect(model().attribute("currentPeriod", "2026-01"))
                .andExpect(model().attribute("previousPeriod", "2025-12"))
                .andExpect(model().attribute("nextPeriod", "2026-02"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString(
                        "/dashboard?period=2025-12&amp;currency=USD")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString(
                        "/dashboard?period=2026-02&amp;currency=USD")));
    }

    @Test
    void balance_subtractsExpenseFromIncome_treatingMissingTotalsAsZero() {
        assertThat(DashboardController.balance(new BigDecimal("10.00"), new BigDecimal("2.50")))
                .isEqualByComparingTo("7.50");
        assertThat(DashboardController.balance(null, new BigDecimal("3.00"))).isEqualByComparingTo("-3.00");
        assertThat(DashboardController.balance(new BigDecimal("4.00"), null)).isEqualByComparingTo("4.00");
    }

    @Test
    void dashboard_showsTheAdminResetNoticeWithItsDateAndTimeToTheUserItBelongsTo() throws Exception {
        Instant resetAt = PinnedClockConfig.clockAt(PinnedClockConfig.TODAY).instant().minusSeconds(3 * 3600);
        when(resetNotice.noticeFor(1L)).thenReturn(java.util.Optional.of(resetAt));

        mockMvc.perform(get("/dashboard").with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andExpect(model().attribute("adminResetNotice", resetAt))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("enlace emitido por el administrador")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("(hace 3 h)")));
    }

    @Test
    void dashboard_showsNoNoticeToAUserWithoutAnAdminReset() throws Exception {
        when(resetNotice.noticeFor(1L)).thenReturn(java.util.Optional.of(Instant.parse("2026-10-07T07:00:00Z")));

        mockMvc.perform(get("/dashboard").with(user(TestUsers.principal(2))))
                .andExpect(status().isOk())
                .andExpect(model().attributeDoesNotExist("adminResetNotice"))
                .andExpect(content().string(org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString("enlace emitido por el administrador"))));
    }
}
