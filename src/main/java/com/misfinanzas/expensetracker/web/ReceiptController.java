package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.domain.TransactionType;
import com.misfinanzas.expensetracker.extraction.ExtractionResult;
import com.misfinanzas.expensetracker.extraction.MediaTypeSniffer;
import com.misfinanzas.expensetracker.extraction.ReceiptExtractionService;
import com.misfinanzas.expensetracker.security.RateLimiter;
import com.misfinanzas.expensetracker.security.CurrentUserId;
import com.misfinanzas.expensetracker.service.TransactionCommand;
import com.misfinanzas.expensetracker.service.TransactionService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.io.IOException;
import java.time.Duration;
import java.util.Optional;

/**
 * Handles the receipt-photo capture flow (spec: "Photo-to-Expense
 * Extraction", "Extraction Failure Fallback"): upload -> extract -> render
 * a confirmation screen -> persist only on explicit confirm. Confirmed
 * receipt transactions are always EXPENSE (receipts never represent
 * income).
 */
@Controller
public class ReceiptController {

    private static final Logger log = LoggerFactory.getLogger(ReceiptController.class);

    /** Each upload may trigger a paid provider call, so every user gets a small hourly budget. */
    static final int MAX_UPLOADS_PER_HOUR = 20;
    static final Duration UPLOAD_WINDOW = Duration.ofHours(1);

    private final ReceiptExtractionService receiptExtractor;
    private final TransactionService transactionService;
    private final RateLimiter rateLimiter;
    private final ViewerCurrencyResolver defaultCurrency;

    public ReceiptController(ReceiptExtractionService receiptExtractor, TransactionService transactionService,
                             RateLimiter rateLimiter, ViewerCurrencyResolver defaultCurrency) {
        this.receiptExtractor = receiptExtractor;
        this.transactionService = transactionService;
        this.rateLimiter = rateLimiter;
        this.defaultCurrency = defaultCurrency;
    }

    @GetMapping("/upload")
    public String uploadForm(@CurrentUserId long userId, Model model) {
        addKeyHint(userId, model);
        return "upload";
    }

    @PostMapping("/upload")
    public String upload(@CurrentUserId long userId, @RequestParam("photo") MultipartFile photo, Model model,
                         HttpServletRequest request, HttpServletResponse response) {
        if (!rateLimiter.tryAcquire("upload:" + userId, MAX_UPLOADS_PER_HOUR, UPLOAD_WINDOW)) {
            log.warn("Receipt upload rate limit reached: userId={}", userId);
            response.setStatus(429);
            model.addAttribute("uploadRateLimited", true);
            addKeyHint(userId, model);
            return "upload";
        }
        if (photo.isEmpty()) {
            return rejectUnsupported(userId, photo, model, response);
        }

        byte[] bytes;
        try {
            bytes = photo.getBytes();
        } catch (IOException e) {
            log.warn("Could not read uploaded photo, falling back to manual entry", e);
            return renderUnreadableFallback(userId, request, model);
        }
        // The declared type is client-controlled: only a body whose magic bytes
        // agree with it reaches the provider, and the sniffed type is what is sent.
        Optional<String> mediaType = MediaTypeSniffer.verified(bytes, photo.getContentType());
        if (mediaType.isEmpty()) {
            return rejectUnsupported(userId, photo, model, response);
        }

        ExtractionResult result = receiptExtractor.extract(userId, bytes, mediaType.get());

        model.addAttribute("form", toForm(userId, result, defaultCurrency.resolve(userId, request)));
        model.addAttribute("formAction", "/confirm");
        model.addAttribute("unreadableNotice", !result.readable());
        addCategories(model, userId);
        return "confirm";
    }

    private String rejectUnsupported(long userId, MultipartFile photo, Model model, HttpServletResponse response) {
        log.warn("Rejected receipt upload: contentType={} empty={}", LogSanitizer.clean(photo.getContentType()),
                photo.isEmpty());
        response.setStatus(HttpServletResponse.SC_UNSUPPORTED_MEDIA_TYPE);
        model.addAttribute("uploadError", true);
        addKeyHint(userId, model);
        return "upload";
    }

    /** Signed-in users who never saved a provider key are pointed to /settings; their upload ends in manual entry. */
    private void addKeyHint(long userId, Model model) {
        model.addAttribute("aiKeyMissing", !receiptExtractor.hasKey(userId));
    }

    private String renderUnreadableFallback(long userId, HttpServletRequest request, Model model) {
        model.addAttribute("form", toForm(userId, ExtractionResult.unreadable(),
                defaultCurrency.resolve(userId, request)));
        model.addAttribute("formAction", "/confirm");
        model.addAttribute("unreadableNotice", true);
        addCategories(model, userId);
        return "confirm";
    }

    /** The user's categories, for the category select of {@code confirm.html}. */
    private void addCategories(Model model, long userId) {
        model.addAttribute("categories", transactionService.categories(userId));
    }

    @PostMapping("/confirm")
    public String confirm(@CurrentUserId long userId, @Valid @ModelAttribute("form") TransactionForm form,
                          BindingResult bindingResult, Model model, RedirectAttributes redirect) {
        FormValidation.requireCategoryForExpense(form, bindingResult);
        if (bindingResult.hasErrors()) {
            log.warn("Rejected receipt confirmation due to validation errors: {}", bindingResult.getFieldErrors());
            model.addAttribute("formAction", "/confirm");
            addCategories(model, userId);
            return "confirm";
        }
        boolean first = !transactionService.hasTransactions(userId);
        transactionService.save(userId, TransactionType.EXPENSE, toCommand(form));
        if (first) {
            AnalyticsEvent.FIRST_TRANSACTION_CREATED.flash(redirect);
        }
        log.info("Receipt confirmed and saved as expense");
        return "redirect:/dashboard";
    }

    private TransactionCommand toCommand(TransactionForm form) {
        return new TransactionCommand(form.getAmount(), form.getCurrency(), form.getDate(), form.getConcept(),
                form.getCategoryId(), form.getNewCategory());
    }

    /**
     * The confirm form for an extraction. The suggested category preselects the user's matching category
     * (by normalized name); a suggestion the user has no category for prefills the new-category field. The
     * currency is the one printed on the receipt; when the model saw none, or the photo was unreadable, it is the
     * user's default currency (issue #147).
     */
    private TransactionForm toForm(long userId, ExtractionResult result, String fallbackCurrency) {
        TransactionForm form = new TransactionForm();
        form.setType(TransactionType.EXPENSE);
        form.setCurrency(fallbackCurrency);
        if (result.readable()) {
            form.setAmount(result.total());
            if (result.currency() != null) {
                form.setCurrency(result.currency());
            }
            form.setDate(result.date());
            form.setConcept(result.merchant());
            // A readable scan without a description: the field stays empty and a hint says why.
            form.setConceptMissing(result.merchant() == null || result.merchant().isBlank());
            transactionService.existingCategory(userId, result.category()).ifPresentOrElse(
                    category -> form.setCategoryId(category.getId()),
                    () -> form.setNewCategory(result.category()));
        }
        return form;
    }
}
