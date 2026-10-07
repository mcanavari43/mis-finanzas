package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.repository.CategoryRepository;
import com.misfinanzas.expensetracker.service.BudgetService;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.math.BigDecimal;

/**
 * Lists monthly category budgets and lets the user add one (or change the
 * limit of an existing category/currency pair), edit a limit, or remove a
 * budget. Plain same-origin POST forms, compatible with SameOriginWriteFilter.
 */
@Controller
@RequestMapping("/budgets")
public class BudgetController {

    private static final Logger log = LoggerFactory.getLogger(BudgetController.class);

    private final BudgetService budgetService;
    private final CategoryRepository categoryRepository;

    public BudgetController(BudgetService budgetService, CategoryRepository categoryRepository) {
        this.budgetService = budgetService;
        this.categoryRepository = categoryRepository;
    }

    @GetMapping
    public String list(Model model) {
        if (!model.containsAttribute("form")) {
            model.addAttribute("form", new BudgetForm());
        }
        model.addAttribute("budgets", budgetService.findAll());
        model.addAttribute("categories", categoryRepository.findAllByOrderByDisplayNameAsc());
        return "budgets";
    }

    @PostMapping
    public String save(@Valid @ModelAttribute("form") BudgetForm form, BindingResult bindingResult, Model model) {
        if (bindingResult.hasErrors()) {
            log.warn("Rejected budget due to validation errors: {}", bindingResult.getFieldErrors());
            return list(model);
        }
        budgetService.save(form.getCategoryId(), form.getCurrency(), form.getMonthlyLimit());
        log.info("Budget saved: categoryId={} currency={}", form.getCategoryId(), form.getCurrency());
        return "redirect:/budgets";
    }

    @PostMapping("/{id}")
    public String updateLimit(@PathVariable Long id, @RequestParam(required = false) BigDecimal monthlyLimit,
                              Model model) {
        if (monthlyLimit == null || monthlyLimit.signum() <= 0 || monthlyLimit.scale() > 2) {
            log.warn("Rejected budget limit update for id={}", id);
            model.addAttribute("limitError", id);
            return list(model);
        }
        budgetService.updateLimit(id, monthlyLimit);
        log.info("Budget limit updated: id={}", id);
        return "redirect:/budgets";
    }

    @PostMapping("/{id}/delete")
    public String delete(@PathVariable Long id) {
        budgetService.delete(id);
        log.info("Budget deleted: id={}", id);
        return "redirect:/budgets";
    }
}
