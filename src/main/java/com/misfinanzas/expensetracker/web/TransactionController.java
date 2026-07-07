package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.domain.Transaction;
import com.misfinanzas.expensetracker.domain.TransactionType;
import com.misfinanzas.expensetracker.repository.TransactionRepository;
import com.misfinanzas.expensetracker.service.TransactionService;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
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
    public String create(@ModelAttribute TransactionForm form) {
        transactionService.save(form.getType(), form.getAmount(), form.getCurrency(), form.getDate(),
                form.getConcept(), form.getCategory());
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
    public String update(@PathVariable Long id, @ModelAttribute TransactionForm form) {
        transactionService.edit(id, form.getAmount(), form.getCurrency(), form.getDate(), form.getConcept(),
                form.getCategory());
        return "redirect:/transactions";
    }

    @PostMapping("/{id}/delete")
    public String delete(@PathVariable Long id) {
        transactionService.delete(id);
        return "redirect:/transactions";
    }

    @GetMapping
    public String list(Model model) {
        model.addAttribute("transactions", transactionRepository.findAll());
        return "ledger";
    }
}
