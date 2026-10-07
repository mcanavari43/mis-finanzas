package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.service.InsightsService;
import com.misfinanzas.expensetracker.service.TransactionService;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.time.Clock;
import java.time.YearMonth;
import java.util.List;

/**
 * Monthly insights and budget progress for one month and one currency,
 * resolved with exactly the dashboard's period and currency rules.
 */
@Controller
public class InsightsController {

    private final InsightsService insightsService;
    private final TransactionService transactionService;
    private final Clock clock;

    public InsightsController(InsightsService insightsService, TransactionService transactionService, Clock clock) {
        this.insightsService = insightsService;
        this.transactionService = transactionService;
        this.clock = clock;
    }

    @GetMapping("/insights")
    public String insights(@RequestParam(required = false) String period,
                           @RequestParam(required = false) String currency, Model model) {
        PeriodResolver.Period resolved = PeriodResolver.resolve(period, clock);
        YearMonth month = YearMonth.from(resolved.from());
        List<String> currencies = transactionService.currenciesInPeriod(resolved.from(), resolved.to());
        String selectedCurrency = DashboardController.resolveCurrency(currency, currencies);

        model.addAttribute("currentPeriod", month.toString());
        model.addAttribute("previousPeriod", month.minusMonths(1).toString());
        model.addAttribute("nextPeriod", month.plusMonths(1).toString());
        model.addAttribute("periodStart", resolved.from());
        model.addAttribute("currencies", currencies);
        model.addAttribute("selectedCurrency", selectedCurrency);
        model.addAttribute("insights", insightsService.insights(month, selectedCurrency));
        return "insights";
    }
}
