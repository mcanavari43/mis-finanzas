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

import java.time.Clock;
import java.time.YearMonth;
import java.util.NoSuchElementException;

/**
 * Manual income/expense entry, edit, delete, and the ledger list (spec:
 * "Manual income entry", "Transaction Edit and Delete"). The edit-form
 * prefill reads straight through {@link TransactionRepository}; writes and
 * the ledger's range queries go through {@link TransactionService}.
 *
 * <p>The ledger shows one range at a time (see {@link LedgerRange}): the
 * current month by default, a {@code period} month, or a custom
 * {@code from}/{@code to} range. Edit and delete carry that range so the
 * user returns to the same view; a new transaction redirects to its own
 * month so the saved row is visible.
 */
@Controller
@RequestMapping("/transactions")
public class TransactionController {

    private static final Logger log = LoggerFactory.getLogger(TransactionController.class);
    private static final String LEDGER = "/transactions";

    private final TransactionService transactionService;
    private final TransactionRepository transactionRepository;
    private final Clock clock;

    public TransactionController(TransactionService transactionService,
                                  TransactionRepository transactionRepository, Clock clock) {
        this.transactionService = transactionService;
        this.transactionRepository = transactionRepository;
        this.clock = clock;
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
        log.info("Transaction saved: type={} concept={}", form.getType(), LogSanitizer.clean(form.getConcept()));
        return "redirect:" + LedgerRange.ofMonth(YearMonth.from(form.getDate())).toUri();
    }

    @GetMapping("/{id}/edit")
    public String editForm(@PathVariable Long id,
                           @RequestParam(required = false) String period,
                           @RequestParam(required = false) String from,
                           @RequestParam(required = false) String to,
                           Model model) {
        Transaction transaction = transactionRepository.findById(id)
                .orElseThrow(() -> new NoSuchElementException("Transaction not found: " + id));
        model.addAttribute("form", TransactionForm.fromTransaction(transaction));
        addEditAttributes(model, id, returnRange(period, from, to));
        return "confirm";
    }

    @PostMapping("/{id}")
    public String update(@PathVariable Long id, @Valid @ModelAttribute("form") TransactionForm form,
                          BindingResult bindingResult,
                          @RequestParam(required = false) String period,
                          @RequestParam(required = false) String from,
                          @RequestParam(required = false) String to,
                          Model model) {
        LedgerRange returnRange = returnRange(period, from, to);
        FormValidation.requireCategoryForExpense(form, bindingResult);
        if (bindingResult.hasErrors()) {
            log.warn("Rejected transaction update (id={}) due to validation errors: {}", id,
                    bindingResult.getFieldErrors());
            addEditAttributes(model, id, returnRange);
            return "confirm";
        }
        transactionService.edit(id, toCommand(form));
        log.info("Transaction edited: id={}", id);
        return "redirect:" + ledgerUri(returnRange);
    }

    @PostMapping("/{id}/delete")
    public String delete(@PathVariable Long id,
                         @RequestParam(required = false) String period,
                         @RequestParam(required = false) String from,
                         @RequestParam(required = false) String to) {
        transactionService.delete(id);
        log.info("Transaction deleted: id={}", id);
        return "redirect:" + ledgerUri(returnRange(period, from, to));
    }

    @GetMapping
    public String list(@RequestParam(required = false) String period,
                       @RequestParam(required = false) String from,
                       @RequestParam(required = false) String to,
                       Model model) {
        LedgerRange range = LedgerRange.resolve(period, from, to, clock);
        if (range.noticeKey() != null) {
            log.warn("Rejected ledger range from={} to={}, showing the current month", LogSanitizer.clean(from),
                    LogSanitizer.clean(to));
        }
        model.addAttribute("range", range);
        model.addAttribute("rangeNotice", range.noticeKey());
        model.addAttribute("previousPeriod", range.previousMonth().toString());
        model.addAttribute("nextPeriod", range.nextMonth().toString());
        model.addAttribute("transactions", transactionService.transactionsInPeriod(range.from(), range.to()));
        model.addAttribute("summaries", transactionService.ledgerSummary(range.from(), range.to()));
        return "ledger";
    }

    /**
     * The ledger range to return to after an edit or delete, or {@code null}
     * when none was carried or it was invalid (then the plain ledger is used).
     */
    private LedgerRange returnRange(String period, String from, String to) {
        boolean carried = (period != null && !period.isBlank()) || (from != null && !from.isBlank())
                || (to != null && !to.isBlank());
        if (!carried) {
            return null;
        }
        LedgerRange range = LedgerRange.resolve(period, from, to, clock);
        return range.noticeKey() == null ? range : null;
    }

    private static String ledgerUri(LedgerRange range) {
        return range != null ? range.toUri() : LEDGER;
    }

    private static void addEditAttributes(Model model, Long id, LedgerRange returnRange) {
        model.addAttribute("formAction", "/transactions/" + id);
        model.addAttribute("editing", true);
        model.addAttribute("returnRange", returnRange);
        model.addAttribute("cancelUrl", ledgerUri(returnRange));
    }

    private TransactionCommand toCommand(TransactionForm form) {
        return new TransactionCommand(form.getAmount(), form.getCurrency(), form.getDate(), form.getConcept(),
                form.getCategory());
    }
}
