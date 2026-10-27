package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.security.CurrentUserId;
import com.misfinanzas.expensetracker.service.InsightsService;
import com.misfinanzas.expensetracker.service.InsightsService.MonthlyInsights;
import com.misfinanzas.expensetracker.service.TransactionService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.time.Clock;
import java.time.YearMonth;
import java.util.List;
import java.util.Locale;

/**
 * Monthly insights and budget progress for one month and one currency,
 * resolved with exactly the dashboard's period and currency rules, worded in
 * the user's chosen {@link Tone}.
 */
@Controller
public class InsightsController {

    private final InsightsService insightsService;
    private final TransactionService transactionService;
    private final ToneCopy toneCopy;
    private final TonePreferenceResolver tonePreferenceResolver;
    private final Clock clock;
    private final ViewerCurrencyResolver defaultCurrency;

    public InsightsController(InsightsService insightsService, TransactionService transactionService,
                              ToneCopy toneCopy, TonePreferenceResolver tonePreferenceResolver, Clock clock,
                              ViewerCurrencyResolver defaultCurrency) {
        this.insightsService = insightsService;
        this.transactionService = transactionService;
        this.toneCopy = toneCopy;
        this.tonePreferenceResolver = tonePreferenceResolver;
        this.clock = clock;
        this.defaultCurrency = defaultCurrency;
    }

    @GetMapping("/insights")
    public String insights(@CurrentUserId long userId,
                           @RequestParam(required = false) String period,
                           @RequestParam(required = false) String currency,
                           HttpServletRequest request, Locale locale, Model model) {
        PeriodResolver.Period resolved = PeriodResolver.resolve(period, clock);
        YearMonth month = YearMonth.from(resolved.from());
        List<String> currencies = transactionService.currenciesInPeriod(userId, resolved.from(), resolved.to());
        String userDefault = defaultCurrency.resolve(userId, request);
        String selectedCurrency = DashboardController.resolveCurrency(currency, currencies, userDefault);
        MonthlyInsights insights = insightsService.insights(userId, month, selectedCurrency);
        Tone tone = tonePreferenceResolver.resolve(request);

        model.addAttribute("currentPeriod", month.toString());
        model.addAttribute("previousPeriod", month.minusMonths(1).toString());
        model.addAttribute("nextPeriod", month.plusMonths(1).toString());
        model.addAttribute("periodStart", resolved.from());
        model.addAttribute("currencies", currencies);
        model.addAttribute("selectedCurrency", selectedCurrency);
        // The budgets link leaves the currency out when it is this one: Customize falls back to the same default.
        model.addAttribute("defaultCurrency", userDefault);
        model.addAttribute("insights", insights);
        // One page assigner, used in display order, so same-type items never repeat a variant.
        ToneCopy.Page copy = toneCopy.page(tone, month, locale);
        model.addAttribute("highlightTexts", insights.highlights().stream().map(copy::text).toList());
        model.addAttribute("cutBackTexts", insights.cutBacks().stream().map(copy::text).toList());
        model.addAttribute("budgetLabels", insights.budgets().stream()
                .map(b -> copy.budgetLabel(b.state(), b.categoryName())).toList());
        return "insights";
    }
}
