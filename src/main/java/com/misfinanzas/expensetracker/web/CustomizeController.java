package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.domain.CategoryBudget;
import com.misfinanzas.expensetracker.security.CurrentUserId;
import com.misfinanzas.expensetracker.service.BudgetService;
import com.misfinanzas.expensetracker.service.CategoryService;
import jakarta.servlet.http.HttpServletRequest;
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
import java.time.Clock;
import java.time.DateTimeException;
import java.time.YearMonth;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * The Customize page: the user's categories with their colour, usage and monthly budget in one currency and
 * one month ({@code ?month=2026-11}, the current month by default). A budget is saved "from that month on":
 * it does not touch earlier months. All budgets are saved with one submit (an empty limit means no budget from
 * that month on); the category changes post to
 * {@link CategoryController}, which answers back here.
 */
@Controller
@RequestMapping("/customize")
public class CustomizeController {

    /**
     * A budget version is written for the month the user is editing, and a typo or a hand-made request must not
     * leave rows decades away that nobody will ever look at (or scatter versions that make the history hard to
     * read). Ten years back covers any ledger the app can hold; two years ahead lets the user plan, no more.
     */
    static final int MONTHS_BACK_ALLOWED = 10 * 12;
    static final int MONTHS_AHEAD_ALLOWED = 2 * 12;

    private static final Logger log = LoggerFactory.getLogger(CustomizeController.class);

    private final CategoryService categoryService;
    private final BudgetService budgetService;
    private final Clock clock;
    private final ViewerCurrencyResolver defaultCurrency;

    public CustomizeController(CategoryService categoryService, BudgetService budgetService, Clock clock,
                               ViewerCurrencyResolver defaultCurrency) {
        this.categoryService = categoryService;
        this.budgetService = budgetService;
        this.clock = clock;
        this.defaultCurrency = defaultCurrency;
    }

    /** Without a (valid) {@code currency} the page edits the budgets of the user's default currency (issue #147). */
    @GetMapping
    public String show(@CurrentUserId long userId, @RequestParam(required = false) String currency,
                       @RequestParam(required = false) String month, HttpServletRequest request, Model model) {
        String normalized = BudgetLimitsForm.normalizeCurrency(currency);
        String chosen = BudgetLimitsForm.isValidCurrency(normalized) ? normalized
                : defaultCurrency.resolve(userId, request);
        // Same rules as Insights (a malformed month is the current month), narrowed to the editable window.
        YearMonth chosenMonth = YearMonth.from(PeriodResolver.resolve(month, clock).from());
        if (!isEditable(chosenMonth)) {
            chosenMonth = YearMonth.now(clock);
        }
        if (!model.containsAttribute("limits")) {
            Map<Long, String> limits = new HashMap<>();
            budgetService.limitsInForce(userId, chosen, chosenMonth)
                    .forEach((categoryId, limit) -> limits.put(categoryId, limit.toPlainString()));
            model.addAttribute("limits", limits);
        }
        model.addAttribute("currency", chosen);
        model.addAttribute("month", chosenMonth.toString());
        model.addAttribute("monthStart", chosenMonth.atDay(1));
        // No link past the window: the page would only land on the current month again.
        model.addAttribute("previousMonth", isEditable(chosenMonth.minusMonths(1))
                ? chosenMonth.minusMonths(1).toString() : null);
        model.addAttribute("nextMonth", isEditable(chosenMonth.plusMonths(1))
                ? chosenMonth.plusMonths(1).toString() : null);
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
     * Saves every budget of the form's currency from the form's month on, at once; nothing is saved while any
     * limit is invalid. Every outcome is a redirect back to the page (post/redirect/get): a rejected form
     * flashes what was typed, the invalid rows and the error, so the page shows them again without re-posting on
     * reload.
     */
    @PostMapping("/budgets")
    public String saveBudgets(@CurrentUserId long userId, @ModelAttribute("budgetsForm") BudgetLimitsForm form,
                              BindingResult bindingResult, HttpServletRequest request, RedirectAttributes redirect) {
        if (bindingResult.hasErrors()) {
            // Only a hand-made request has a key that is not a category id.
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        String currency = BudgetLimitsForm.isValidCurrency(form.getCurrency()) ? form.getCurrency() : null;
        String userDefault = defaultCurrency.resolve(userId, request);
        // A form rendered before months existed has no month: it means the current one.
        YearMonth month = parseMonth(form.getMonth());
        if (month == null || currency == null) {
            // Whichever part is valid is kept, so the user lands where they were.
            redirect.addFlashAttribute("error", month == null ? "customize.monthInvalid" : "customize.currencyInvalid");
            return backTo(currency, month, userDefault, redirect);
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
            return backTo(currency, month, userDefault, redirect);
        }
        budgetService.saveMonthlyLimits(userId, currency, month, limits);
        log.info("Budgets saved: currency={} month={} categories={}", currency, month, limits.size());
        redirect.addFlashAttribute("notice", "customize.budgetsSaved");
        redirect.addFlashAttribute("noticeArg", currency);
        return backTo(currency, month, userDefault, redirect);
    }

    private boolean isEditable(YearMonth month) {
        YearMonth now = YearMonth.now(clock);
        return !month.isBefore(now.minusMonths(MONTHS_BACK_ALLOWED)) && !month.isAfter(now.plusMonths(MONTHS_AHEAD_ALLOWED));
    }

    /** The month of a posted form: blank is the current month, anything unparseable or outside the window is null. */
    private YearMonth parseMonth(String typed) {
        if (typed == null || typed.isBlank()) {
            return YearMonth.now(clock);
        }
        try {
            YearMonth parsed = YearMonth.parse(typed.trim());
            return PeriodResolver.isSupportedYear(parsed.getYear()) && isEditable(parsed) ? parsed : null;
        } catch (DateTimeException e) {
            return null;
        }
    }

    /**
     * The page again, in the month and currency that were being edited (either may be unknown: null). The
     * currency is left out of the URL when it is the user's default, which the page falls back to anyway.
     */
    private static String backTo(String currency, YearMonth month, String userDefault, RedirectAttributes redirect) {
        if (month != null) {
            redirect.addAttribute("month", month.toString());
        }
        if (currency != null && !currency.equals(userDefault)) {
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
