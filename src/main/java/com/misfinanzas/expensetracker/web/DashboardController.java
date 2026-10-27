package com.misfinanzas.expensetracker.web;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.misfinanzas.expensetracker.security.CurrentUserId;
import com.misfinanzas.expensetracker.service.AdminResetNoticeService;
import com.misfinanzas.expensetracker.service.CategoryChart;
import com.misfinanzas.expensetracker.service.InsightsService;
import com.misfinanzas.expensetracker.service.TransactionService;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.MessageSource;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.YearMonth;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Renders the dashboard: period income/expense totals and the expense
 * category percentage breakdown (spec: "Period Income vs. Expense Totals",
 * "Category Percentage Breakdown").
 *
 * <p>Amounts are never converted or summed across currencies, so every
 * figure on the page is scoped to one selected currency, the category chart
 * included (see {@link CategoryChart}: seven categories and "Others" at most). The currencies
 * present in the period are offered as selectable options. Below the chart, the same expenses are split into
 * fixed and variable categories.
 */
@Controller
public class DashboardController {

    private static final Logger log = LoggerFactory.getLogger(DashboardController.class);

    private static final Pattern CURRENCY_CODE = Pattern.compile("[A-Z]{3}");

    private final TransactionService transactionService;
    private final ObjectMapper objectMapper;
    private final InsightsService insightsService;
    private final ToneCopy toneCopy;
    private final TonePreferenceResolver tonePreferenceResolver;
    private final Clock clock;
    private final AdminResetNoticeService resetNotice;
    private final MessageSource messages;
    private final ViewerCurrencyResolver defaultCurrency;

    public DashboardController(TransactionService transactionService, ObjectMapper objectMapper,
                               InsightsService insightsService, ToneCopy toneCopy,
                               TonePreferenceResolver tonePreferenceResolver, Clock clock,
                               AdminResetNoticeService resetNotice, MessageSource messages,
                               ViewerCurrencyResolver defaultCurrency) {
        this.transactionService = transactionService;
        this.objectMapper = objectMapper;
        this.insightsService = insightsService;
        this.toneCopy = toneCopy;
        this.tonePreferenceResolver = tonePreferenceResolver;
        this.clock = clock;
        this.resetNotice = resetNotice;
        this.messages = messages;
        this.defaultCurrency = defaultCurrency;
    }

    @GetMapping("/dashboard")
    public String dashboard(@CurrentUserId long userId,
                            @RequestParam(required = false) String period,
                            @RequestParam(required = false) String currency,
                            HttpServletRequest request, Locale locale, Model model) {
        PeriodResolver.Period resolved = PeriodResolver.resolve(period, clock);
        List<String> currencies = transactionService.currenciesInPeriod(userId, resolved.from(), resolved.to());
        String selectedCurrency = resolveCurrency(currency, currencies, defaultCurrency.resolve(userId, request));
        log.info("Dashboard requested for period={} currency={} (resolved {} to {}, {})", LogSanitizer.clean(period),
                LogSanitizer.clean(currency),
                resolved.from(), resolved.to(), selectedCurrency);
        // One query for both: the fixed/variable split covers every category, before the chart groups any.
        TransactionService.Spending spending =
                transactionService.spending(userId, resolved.from(), resolved.to(), selectedCurrency);
        // At most eight slices (seven categories and "Others"), built here so the chart JSON is already final.
        CategoryChart chart = CategoryChart.of(spending.categories(),
                messages.getMessage("dashboard.otherCategories", null, locale));

        BigDecimal incomeTotal = transactionService.incomeTotal(userId, resolved.from(), resolved.to(), selectedCurrency);
        BigDecimal expenseTotal = transactionService.expenseTotal(userId, resolved.from(), resolved.to(), selectedCurrency);
        YearMonth month = YearMonth.from(resolved.from());

        model.addAttribute("period", period);
        model.addAttribute("currentPeriod", month.toString());
        model.addAttribute("previousPeriod", month.minusMonths(1).toString());
        model.addAttribute("nextPeriod", month.plusMonths(1).toString());
        model.addAttribute("periodStart", resolved.from());
        model.addAttribute("currencies", currencies);
        model.addAttribute("selectedCurrency", selectedCurrency);
        model.addAttribute("incomeTotal", incomeTotal);
        model.addAttribute("expenseTotal", expenseTotal);
        model.addAttribute("balance", balance(incomeTotal, expenseTotal));
        model.addAttribute("breakdown", chart.slices());
        model.addAttribute("breakdownJson", toJson(chart.slices()));
        model.addAttribute("allCategories", chart.grouped() ? chart.all() : List.of());
        model.addAttribute("kindSplit", spending.kinds());
        model.addAttribute("insightSummary", insightSummary(userId, month, selectedCurrency, currencies, request, locale));
        resetNotice.noticeFor(userId).ifPresent(day -> model.addAttribute("adminResetNotice", day));
        return "dashboard";
    }

    /**
     * An explicit, well-formed {@code currency} param wins when the period
     * uses it or has no rows at all. A currency the period does not use
     * (e.g. carried over by the period form's hidden input from another
     * month) is ignored, so the default rule applies: the user's default
     * currency when the period has rows in it or no rows at all, else the
     * period's most-used currency.
     *
     * @param defaultCurrency the user's default currency (see {@link ViewerCurrencyResolver}), passed in so
     *                        the rule stays a pure function
     */
    static String resolveCurrency(String requested, List<String> currenciesInPeriod, String defaultCurrency) {
        if (requested != null) {
            String normalized = requested.trim().toUpperCase(Locale.ROOT);
            if (CURRENCY_CODE.matcher(normalized).matches()
                    && (currenciesInPeriod.isEmpty() || currenciesInPeriod.contains(normalized))) {
                return normalized;
            }
        }
        if (currenciesInPeriod.isEmpty() || currenciesInPeriod.contains(defaultCurrency)) {
            return defaultCurrency;
        }
        return currenciesInPeriod.get(0);
    }

    /** Income minus expense for the selected currency; a missing total counts as zero. */
    static BigDecimal balance(BigDecimal incomeTotal, BigDecimal expenseTotal) {
        BigDecimal income = incomeTotal != null ? incomeTotal : BigDecimal.ZERO;
        BigDecimal expense = expenseTotal != null ? expenseTotal : BigDecimal.ZERO;
        return income.subtract(expense);
    }

    /** The month's first insight highlight in the chosen tone, or null when there is none. */
    private String insightSummary(long userId, YearMonth month, String currency, List<String> currencies,
                                  HttpServletRequest request, Locale locale) {
        if (currencies.isEmpty()) {
            return null;
        }
        InsightsService.MonthlyInsights insights = insightsService.insights(userId, month, currency);
        if (insights == null || insights.highlights().isEmpty()) {
            return null;
        }
        return toneCopy.text(insights.highlights().getFirst(), tonePreferenceResolver.resolve(request), month,
                locale);
    }

    private String toJson(List<TransactionService.CategoryBreakdown> breakdown) {
        try {
            return objectMapper.writeValueAsString(breakdown);
        } catch (JsonProcessingException e) {
            return "[]";
        }
    }
}
