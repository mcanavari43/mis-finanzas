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

/**
 * Renders the dashboard: period income/expense totals and the expense
 * category percentage breakdown (spec: "Period Income vs. Expense Totals",
 * "Category Percentage Breakdown").
 */
@Controller
public class DashboardController {

    private static final Logger log = LoggerFactory.getLogger(DashboardController.class);

    private final TransactionService transactionService;
    private final ObjectMapper objectMapper;

    public DashboardController(TransactionService transactionService, ObjectMapper objectMapper) {
        this.transactionService = transactionService;
        this.objectMapper = objectMapper;
    }

    @GetMapping("/dashboard")
    public String dashboard(@RequestParam(required = false) String period, Model model) {
        PeriodResolver.Period resolved = PeriodResolver.resolve(period);
        log.info("Dashboard requested for period={} (resolved {} to {})", period, resolved.from(), resolved.to());
        List<TransactionService.CategoryBreakdown> breakdown =
                transactionService.categoryBreakdown(resolved.from(), resolved.to());

        model.addAttribute("period", period);
        model.addAttribute("incomeTotal", transactionService.incomeTotal(resolved.from(), resolved.to()));
        model.addAttribute("expenseTotal", transactionService.expenseTotal(resolved.from(), resolved.to()));
        model.addAttribute("breakdown", breakdown);
        model.addAttribute("breakdownJson", toJson(breakdown));
        return "dashboard";
    }

    private String toJson(List<TransactionService.CategoryBreakdown> breakdown) {
        try {
            return objectMapper.writeValueAsString(breakdown);
        } catch (JsonProcessingException e) {
            return "[]";
        }
    }
}
