package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.domain.Transaction;
import com.misfinanzas.expensetracker.domain.TransactionType;
import com.misfinanzas.expensetracker.repository.TransactionRepository;
import com.misfinanzas.expensetracker.service.TransactionCommand;
import com.misfinanzas.expensetracker.service.TransactionService;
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

import java.util.NoSuchElementException;

/**
 * Manual income/expense entry, edit, delete, and the ledger list (spec:
 * "Manual income entry", "Transaction Edit and Delete"). Reads (list,
 * edit-form prefill) go straight through {@link TransactionRepository}
 * since {@link TransactionService}'s public API is write-focused
 * (save/edit/delete); writes always go through the service so category
 * normalization stays centralized.
 */
@Controller
@RequestMapping("/transactions")
public class TransactionController {

    private static final Logger log = LoggerFactory.getLogger(TransactionController.class);

    private final TransactionService transactionService;
    private final TransactionRepository transactionRepository;

    public TransactionController(TransactionService transactionService,
                                  TransactionRepository transactionRepository) {
        this.transactionService = transactionService;
        this.transactionRepository = transactionRepository;
    }

    @GetMapping("/new")
    public String newForm(@RequestParam(defaultValue = "EXPENSE") TransactionType type, Model model) {
        TransactionForm form = new TransactionForm();
        form.setType(type);
        model.addAttribute("form", form);
        model.addAttribute("formAction", "/transactions");
        return "confirm";
    }

    @PostMapping
    public String create(@Valid @ModelAttribute("form") TransactionForm form, BindingResult bindingResult,
                          Model model) {
        FormValidation.requireCategoryForExpense(form, bindingResult);
        if (bindingResult.hasErrors()) {
            log.warn("Rejected transaction creation due to validation errors: {}", bindingResult.getFieldErrors());
            model.addAttribute("formAction", "/transactions");
            return "confirm";
        }
        transactionService.save(form.getType(), toCommand(form));
        log.info("Transaction saved: type={} concept={}", form.getType(), form.getConcept());
        return "redirect:/transactions";
    }

    @GetMapping("/{id}/edit")
    public String editForm(@PathVariable Long id, Model model) {
        Transaction transaction = transactionRepository.findById(id)
                .orElseThrow(() -> new NoSuchElementException("Transaction not found: " + id));
        model.addAttribute("form", TransactionForm.fromTransaction(transaction));
        model.addAttribute("formAction", "/transactions/" + id);
        model.addAttribute("editing", true);
        return "confirm";
    }

    @PostMapping("/{id}")
    public String update(@PathVariable Long id, @Valid @ModelAttribute("form") TransactionForm form,
                          BindingResult bindingResult, Model model) {
        FormValidation.requireCategoryForExpense(form, bindingResult);
        if (bindingResult.hasErrors()) {
            log.warn("Rejected transaction update (id={}) due to validation errors: {}", id,
                    bindingResult.getFieldErrors());
            model.addAttribute("formAction", "/transactions/" + id);
            model.addAttribute("editing", true);
            return "confirm";
        }
        transactionService.edit(id, toCommand(form));
        log.info("Transaction edited: id={}", id);
        return "redirect:/transactions";
    }

    @PostMapping("/{id}/delete")
    public String delete(@PathVariable Long id) {
        transactionService.delete(id);
        log.info("Transaction deleted: id={}", id);
        return "redirect:/transactions";
    }

    @GetMapping
    public String list(Model model) {
        model.addAttribute("transactions", transactionRepository.findAllByOrderByDateDescIdDesc());
        return "ledger";
    }

    private TransactionCommand toCommand(TransactionForm form) {
        return new TransactionCommand(form.getAmount(), form.getCurrency(), form.getDate(), form.getConcept(),
                form.getCategory());
    }
}
