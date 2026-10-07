package com.misfinanzas.expensetracker.web;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.misfinanzas.expensetracker.service.TransactionService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Renders the dashboard: period income/expense totals and the expense
 * category percentage breakdown (spec: "Period Income vs. Expense Totals",
 * "Category Percentage Breakdown").
 *
 * <p>Amounts are never converted or summed across currencies, so every
 * figure on the page is scoped to one selected currency. The currencies
 * present in the period are offered as selectable options.
 */
@Controller
public class DashboardController {

    private static final Logger log = LoggerFactory.getLogger(DashboardController.class);

    static final String DEFAULT_CURRENCY = "EUR";
    private static final Pattern CURRENCY_CODE = Pattern.compile("[A-Z]{3}");

    private final TransactionService transactionService;
    private final ObjectMapper objectMapper;

    public DashboardController(TransactionService transactionService, ObjectMapper objectMapper) {
        this.transactionService = transactionService;
        this.objectMapper = objectMapper;
    }

    @GetMapping("/dashboard")
    public String dashboard(@RequestParam(required = false) String period,
                            @RequestParam(required = false) String currency, Model model) {
        PeriodResolver.Period resolved = PeriodResolver.resolve(period);
        List<String> currencies = transactionService.currenciesInPeriod(resolved.from(), resolved.to());
        String selectedCurrency = resolveCurrency(currency, currencies);
        log.info("Dashboard requested for period={} currency={} (resolved {} to {}, {})", period, currency,
                resolved.from(), resolved.to(), selectedCurrency);
        List<TransactionService.CategoryBreakdown> breakdown =
                transactionService.categoryBreakdown(resolved.from(), resolved.to(), selectedCurrency);

        model.addAttribute("period", period);
        model.addAttribute("currencies", currencies);
        model.addAttribute("selectedCurrency", selectedCurrency);
        model.addAttribute("incomeTotal",
                transactionService.incomeTotal(resolved.from(), resolved.to(), selectedCurrency));
        model.addAttribute("expenseTotal",
                transactionService.expenseTotal(resolved.from(), resolved.to(), selectedCurrency));
        model.addAttribute("breakdown", breakdown);
        model.addAttribute("breakdownJson", toJson(breakdown));
        return "dashboard";
    }

    /**
     * An explicit, well-formed {@code currency} param wins when the period
     * uses it or has no rows at all. A currency the period does not use
     * (e.g. carried over by the period form's hidden input from another
     * month) is ignored, so the default rule applies: EUR when the period
     * has EUR rows or no rows, else the period's most-used currency.
     */
    static String resolveCurrency(String requested, List<String> currenciesInPeriod) {
        if (requested != null) {
            String normalized = requested.trim().toUpperCase(Locale.ROOT);
            if (CURRENCY_CODE.matcher(normalized).matches()
                    && (currenciesInPeriod.isEmpty() || currenciesInPeriod.contains(normalized))) {
                return normalized;
            }
        }
        if (currenciesInPeriod.isEmpty() || currenciesInPeriod.contains(DEFAULT_CURRENCY)) {
            return DEFAULT_CURRENCY;
        }
        return currenciesInPeriod.get(0);
    }

    private String toJson(List<TransactionService.CategoryBreakdown> breakdown) {
        try {
            return objectMapper.writeValueAsString(breakdown);
        } catch (JsonProcessingException e) {
            return "[]";
        }
    }
}
