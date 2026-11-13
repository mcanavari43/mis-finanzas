package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.domain.Transaction;
import com.misfinanzas.expensetracker.domain.TransactionType;
import com.misfinanzas.expensetracker.security.CurrentUserId;
import com.misfinanzas.expensetracker.service.DeleteScope;
import com.misfinanzas.expensetracker.service.TransactionCommand;
import com.misfinanzas.expensetracker.service.TransactionService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.MessageSource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.springframework.web.util.UriComponentsBuilder;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.YearMonth;
import java.util.List;
import java.util.Locale;

/**
 * Manual income/expense entry, edit, delete, and the ledger list (spec:
 * "Manual income entry", "Transaction Edit and Delete"). Every read and write goes through
 * {@link TransactionService} with the authenticated user's id; an id that is
 * not the user's is a 404.
 *
 * <p>The ledger shows one range at a time (see {@link LedgerRange}): the
 * current month by default, a {@code period} month, or a custom
 * {@code from}/{@code to} range. Edit and delete carry that range so the
 * user returns to the same view; a new transaction redirects to its own
 * month so the saved row is visible.
 *
 * <p>A new expense can be paid in installments (issue #132): the form's
 * amount is the total, split into monthly expenses by the service, and the
 * user lands on the month of the first installment. Editing an installment
 * edits only that row; deleting one takes a {@link DeleteScope} (only this
 * one, or this and the following ones).
 *
 * <p>{@code export.csv} downloads the same transactions the ledger shows for
 * the same range (issue #31), written by {@link TransactionCsvWriter}.
 */
@Controller
@RequestMapping("/transactions")
public class TransactionController {

    private static final Logger log = LoggerFactory.getLogger(TransactionController.class);
    private static final String LEDGER = "/transactions";
    private static final MediaType CSV = new MediaType("text", "csv", StandardCharsets.UTF_8);

    private final TransactionService transactionService;
    private final Clock clock;
    private final MessageSource messages;
    private final ViewerCurrencyResolver defaultCurrency;

    public TransactionController(TransactionService transactionService, Clock clock, MessageSource messages,
                                 ViewerCurrencyResolver defaultCurrency) {
        this.transactionService = transactionService;
        this.clock = clock;
        this.messages = messages;
        this.defaultCurrency = defaultCurrency;
    }

    /** A new movement starts in the user's default currency (issue #147); editing keeps the movement's own. */
    @GetMapping("/new")
    public String newForm(@CurrentUserId long userId, @RequestParam(defaultValue = "EXPENSE") TransactionType type,
                          HttpServletRequest request, Model model) {
        TransactionForm form = new TransactionForm();
        form.setType(type);
        form.setCurrency(defaultCurrency.resolve(userId, request));
        model.addAttribute("form", form);
        model.addAttribute("formAction", "/transactions");
        addCategories(model, userId);
        return "confirm";
    }

    @PostMapping
    public String create(@CurrentUserId long userId, @Valid @ModelAttribute("form") TransactionForm form,
                         BindingResult bindingResult, Model model, RedirectAttributes redirect) {
        FormValidation.requireCategoryForExpense(form, bindingResult);
        FormValidation.requireValidInstallments(form, bindingResult);
        if (bindingResult.hasErrors()) {
            log.warn("Rejected transaction creation due to validation errors: {}", bindingResult.getFieldErrors());
            model.addAttribute("formAction", "/transactions");
            addCategories(model, userId);
            return "confirm";
        }
        // Read before saving: this is the user's first transaction when none existed. API ingest never gets here.
        boolean firstEver = !transactionService.hasTransactions(userId);
        if (form.isInstallments()) {
            transactionService.saveInstallments(userId, form.getType(), toCommand(form),
                    form.getInstallmentCount(), form.getInstallmentStart());
            log.info("{} saved in {} installments", form.getType(), form.getInstallmentCount());
            YearMonth first = form.getInstallmentStart() != null ? form.getInstallmentStart()
                    : YearMonth.from(form.getDate());
            flashIfFirst(firstEver, redirect);
            return "redirect:" + LedgerRange.ofMonth(first).toUri();
        }
        transactionService.save(userId, form.getType(), toCommand(form));
        log.info("Transaction saved: type={}", form.getType());
        flashIfFirst(firstEver, redirect);
        return "redirect:" + LedgerRange.ofMonth(YearMonth.from(form.getDate())).toUri();
    }

    private static void flashIfFirst(boolean first, RedirectAttributes redirect) {
        if (first) {
            AnalyticsEvent.FIRST_TRANSACTION_CREATED.flash(redirect);
        }
    }

    @GetMapping("/{id}/edit")
    public String editForm(@CurrentUserId long userId, @PathVariable Long id,
                           @RequestParam(required = false) String period,
                           @RequestParam(required = false) String from,
                           @RequestParam(required = false) String to,
                           @RequestParam(defaultValue = "false") boolean review,
                           Model model) {
        Transaction transaction = transactionService.find(userId, id);
        model.addAttribute("form", TransactionForm.fromTransaction(transaction));
        addEditAttributes(model, id, returnRange(period, from, to), review);
        addInstallment(model, transaction);
        addCategories(model, userId);
        return "confirm";
    }

    @PostMapping("/{id}")
    public String update(@CurrentUserId long userId, @PathVariable Long id,
                         @Valid @ModelAttribute("form") TransactionForm form, BindingResult bindingResult,
                          @RequestParam(required = false) String period,
                          @RequestParam(required = false) String from,
                          @RequestParam(required = false) String to,
                          @RequestParam(defaultValue = "false") boolean review,
                          Model model) {
        LedgerRange returnRange = returnRange(period, from, to);
        FormValidation.requireCategoryForExpense(form, bindingResult);
        if (bindingResult.hasErrors()) {
            log.warn("Rejected transaction update (id={}) due to validation errors: {}", id,
                    bindingResult.getFieldErrors());
            addEditAttributes(model, id, returnRange, review);
            addInstallment(model, transactionService.find(userId, id));
            addCategories(model, userId);
            return "confirm";
        }
        transactionService.edit(userId, id, toCommand(form));
        log.info("Transaction edited: id={}", id);
        return "redirect:" + ledgerUri(returnRange, review);
    }

    @PostMapping("/{id}/delete")
    public String delete(@CurrentUserId long userId, @PathVariable Long id,
                         @RequestParam(defaultValue = "ONLY_THIS") DeleteScope scope,
                         @RequestParam(required = false) String period,
                         @RequestParam(required = false) String from,
                         @RequestParam(required = false) String to) {
        transactionService.delete(userId, id, scope);
        log.info("Transaction deleted: id={}, scope={}", id, scope);
        return "redirect:" + ledgerUri(returnRange(period, from, to));
    }

    /**
     * Clears the "to review" flag of an ingested expense (spec R21) and returns to the same range, with the
     * review filter still on when it was.
     */
    @PostMapping("/{id}/reviewed")
    public String reviewed(@CurrentUserId long userId, @PathVariable Long id,
                           @RequestParam(required = false) String period,
                           @RequestParam(required = false) String from,
                           @RequestParam(required = false) String to,
                           @RequestParam(defaultValue = "false") boolean review) {
        transactionService.markReviewed(userId, id);
        log.info("Transaction marked as reviewed: id={}", id);
        return "redirect:" + ledgerUri(returnRange(period, from, to), review);
    }

    @GetMapping
    public String list(@CurrentUserId long userId,
                       @RequestParam(required = false) String period,
                       @RequestParam(required = false) String from,
                       @RequestParam(required = false) String to,
                       @RequestParam(defaultValue = "false") boolean review,
                       Model model) {
        LedgerRange range = ledgerRange(period, from, to);
        model.addAttribute("range", range);
        model.addAttribute("reviewOnly", review);
        model.addAttribute("rangeNotice", range.noticeKey());
        model.addAttribute("previousPeriod", range.previousMonth().toString());
        model.addAttribute("nextPeriod", range.nextMonth().toString());
        List<Transaction> rows = review
                ? transactionService.transactionsNeedingReview(userId, range.from(), range.to())
                : transactionService.transactionsInPeriod(userId, range.from(), range.to());
        model.addAttribute("transactions", rows);
        // Offered next to the filter so the user sees how much is waiting in the range being looked at.
        model.addAttribute("reviewCount", review ? rows.size()
                : transactionService.reviewCount(userId, range.from(), range.to()));
        model.addAttribute("summaries", transactionService.ledgerSummary(userId, range.from(), range.to()));
        return "ledger";
    }

    /** The ledger's range as a CSV download; an invalid range falls back to the current month like the ledger. */
    @GetMapping("/export.csv")
    public ResponseEntity<byte[]> export(@CurrentUserId long userId,
                                         @RequestParam(required = false) String period,
                                         @RequestParam(required = false) String from,
                                         @RequestParam(required = false) String to,
                                         Locale locale) {
        LedgerRange range = ledgerRange(period, from, to);
        byte[] csv = new TransactionCsvWriter(messages, locale)
                .write(transactionService.transactionsInPeriod(userId, range.from(), range.to()));
        ContentDisposition attachment = ContentDisposition.attachment().filename(exportFilename(range)).build();
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .contentType(CSV)
                .header(HttpHeaders.CONTENT_DISPOSITION, attachment.toString())
                .body(csv);
    }

    private LedgerRange ledgerRange(String period, String from, String to) {
        LedgerRange range = LedgerRange.resolve(period, from, to, clock);
        if (range.noticeKey() != null) {
            log.warn("Rejected ledger range from={} to={}, showing the current month", LogSanitizer.clean(from),
                    LogSanitizer.clean(to));
        }
        return range;
    }

    /**
     * {@code transactions-2026-10.csv} for a month, {@code transactions-2026-10-01_2026-10-24.csv} for a custom
     * range: built only from the parsed dates, so always plain ASCII.
     */
    static String exportFilename(LedgerRange range) {
        String label = range.custom() ? range.from() + "_" + range.to() : range.month().toString();
        return "transactions-" + label + ".csv";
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
        return ledgerUri(range, false);
    }

    /** The ledger to return to, with the "to review" filter kept on when the user came from it. */
    private static String ledgerUri(LedgerRange range, boolean review) {
        if (range != null) {
            return range.toUri(review);
        }
        return review ? UriComponentsBuilder.fromPath(LEDGER).queryParam("review", "true").build().toUriString()
                : LEDGER;
    }

    private static void addEditAttributes(Model model, Long id, LedgerRange returnRange, boolean review) {
        model.addAttribute("formAction", "/transactions/" + id);
        model.addAttribute("editing", true);
        model.addAttribute("returnRange", returnRange);
        model.addAttribute("returnReview", review);
        model.addAttribute("cancelUrl", ledgerUri(returnRange, review));
    }

    /** An installment being edited: {@code confirm.html} says that only this one changes. */
    private static void addInstallment(Model model, Transaction transaction) {
        if (transaction.isInstallment()) {
            model.addAttribute("installment", transaction);
        }
    }

    /** The user's categories, for the category select of {@code confirm.html}. */
    private void addCategories(Model model, long userId) {
        model.addAttribute("categories", transactionService.categories(userId));
    }

    private TransactionCommand toCommand(TransactionForm form) {
        return new TransactionCommand(form.getAmount(), form.getCurrency(), form.getDate(), form.getConcept(),
                form.getCategoryId(), form.getNewCategory());
    }
}
