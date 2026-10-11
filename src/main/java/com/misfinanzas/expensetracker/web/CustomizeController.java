package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.domain.CategoryBudget;
import com.misfinanzas.expensetracker.security.CurrentUserId;
import com.misfinanzas.expensetracker.service.BudgetService;
import com.misfinanzas.expensetracker.service.CategoryService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * The Customize page: the user's categories with their colour, usage and monthly budget in one currency.
 * All budgets are saved with one submit (an empty limit means no budget); the category changes post to
 * {@link CategoryController}, which answers back here. In the demo profile the category management is
 * absent, so the page only edits budgets there.
 */
@Controller
@RequestMapping("/customize")
public class CustomizeController {

    static final String DEFAULT_CURRENCY = DashboardController.DEFAULT_CURRENCY;

    private static final Logger log = LoggerFactory.getLogger(CustomizeController.class);

    private final CategoryService categoryService;
    private final BudgetService budgetService;

    public CustomizeController(CategoryService categoryService, BudgetService budgetService) {
        this.categoryService = categoryService;
        this.budgetService = budgetService;
    }

    @GetMapping
    public String show(@CurrentUserId long userId, @RequestParam(required = false) String currency, Model model) {
        String normalized = BudgetLimitsForm.normalizeCurrency(currency);
        String chosen = BudgetLimitsForm.isValidCurrency(normalized) ? normalized : DEFAULT_CURRENCY;
        if (!model.containsAttribute("limits")) {
            Map<Long, String> limits = new HashMap<>();
            budgetService.findByCurrency(userId, chosen).forEach(budget ->
                    limits.put(budget.getCategory().getId(), budget.getMonthlyLimit().toPlainString()));
            model.addAttribute("limits", limits);
        }
        model.addAttribute("currency", chosen);
        model.addAttribute("rows", categoryService.overview(userId));
        model.addAttribute("otherCurrencies", budgetService.findAll(userId).stream()
                .map(CategoryBudget::getCurrency)
                .filter(other -> !other.equals(chosen))
                .distinct()
                .sorted()
                .toList());
        return "customize";
    }

    /**
     * Saves every budget of the form's currency at once; nothing is saved while any limit is invalid. Every
     * outcome is a redirect back to the page (post/redirect/get): a rejected form flashes what was typed, the
     * invalid rows and the error, so the page shows them again without re-posting on reload.
     */
    @PostMapping("/budgets")
    public String saveBudgets(@CurrentUserId long userId, @ModelAttribute("budgetsForm") BudgetLimitsForm form,
                              BindingResult bindingResult, RedirectAttributes redirect) {
        if (bindingResult.hasErrors()) {
            // Only a hand-made request has a key that is not a category id.
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        String currency = form.getCurrency();
        if (!BudgetLimitsForm.isValidCurrency(currency)) {
            redirect.addFlashAttribute("error", "customize.currencyInvalid");
            return "redirect:/customize";
        }
        Map<Long, BigDecimal> limits = new HashMap<>();
        Set<Long> invalid = new HashSet<>();
        form.getLimits().forEach((categoryId, typed) -> {
            if (typed == null || typed.isBlank()) {
                limits.put(categoryId, null);
                return;
            }
            BigDecimal limit = parse(typed.trim());
            if (BudgetLimitsForm.isValidLimit(limit)) {
                limits.put(categoryId, limit);
            } else {
                invalid.add(categoryId);
            }
        });
        if (!invalid.isEmpty()) {
            log.warn("Rejected budgets: {} invalid limit(s)", invalid.size());
            redirect.addFlashAttribute("limits", new HashMap<>(form.getLimits()));
            redirect.addFlashAttribute("invalidLimits", invalid);
            redirect.addFlashAttribute("error", "budgets.limitInvalid");
            return backTo(currency, redirect);
        }
        budgetService.saveMonthlyLimits(userId, currency, limits);
        log.info("Budgets saved: currency={} categories={}", currency, limits.size());
        redirect.addFlashAttribute("notice", "customize.budgetsSaved");
        redirect.addFlashAttribute("noticeArg", currency);
        return backTo(currency, redirect);
    }

    /** The page again, in the currency that was being edited. */
    private static String backTo(String currency, RedirectAttributes redirect) {
        if (!DEFAULT_CURRENCY.equals(currency)) {
            redirect.addAttribute("currency", currency);
        }
        return "redirect:/customize";
    }

    private static BigDecimal parse(String typed) {
        try {
            return new BigDecimal(typed);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
