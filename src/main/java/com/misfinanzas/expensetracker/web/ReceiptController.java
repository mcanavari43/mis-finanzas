package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.domain.TransactionType;
import com.misfinanzas.expensetracker.extraction.ExtractionResult;
import com.misfinanzas.expensetracker.extraction.ReceiptExtractor;
import com.misfinanzas.expensetracker.repository.CategoryRepository;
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
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;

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

    private final ReceiptExtractor receiptExtractor;
    private final CategoryRepository categoryRepository;
    private final TransactionService transactionService;

    public ReceiptController(ReceiptExtractor receiptExtractor, CategoryRepository categoryRepository,
                              TransactionService transactionService) {
        this.receiptExtractor = receiptExtractor;
        this.categoryRepository = categoryRepository;
        this.transactionService = transactionService;
    }

    @GetMapping("/upload")
    public String uploadForm() {
        return "upload";
    }

    @PostMapping("/upload")
    public String upload(@RequestParam("photo") MultipartFile photo, Model model) {
        if (receiptExtractor.isDisabled()) {
            // Scanning is off (e.g. the public demo): go straight to manual entry.
            return "redirect:/transactions/new?type=EXPENSE";
        }
        if (!isSupportedImage(photo)) {
            log.warn("Rejected receipt upload: contentType={} empty={}", LogSanitizer.clean(photo.getContentType()),
                    photo.isEmpty());
            model.addAttribute("uploadError", true);
            return "upload";
        }

        byte[] bytes;
        try {
            bytes = photo.getBytes();
        } catch (IOException e) {
            log.warn("Could not read uploaded photo, falling back to manual entry", e);
            return renderUnreadableFallback(model);
        }

        List<String> knownCategories = categoryRepository.findAll().stream()
                .map(Category::getDisplayName)
                .toList();
        ExtractionResult result = receiptExtractor.extract(bytes, photo.getContentType(), knownCategories);

        model.addAttribute("form", toForm(result));
        model.addAttribute("formAction", "/confirm");
        model.addAttribute("unreadableNotice", !result.readable());
        return "confirm";
    }

    /**
     * Only the formats the extractor can actually send are accepted, so an
     * unsupported image (e.g. HEIC, BMP) is rejected up front instead of
     * silently failing extraction.
     */
    private boolean isSupportedImage(MultipartFile photo) {
        return !photo.isEmpty() && ReceiptExtractor.isSupportedMediaType(photo.getContentType());
    }

    private String renderUnreadableFallback(Model model) {
        model.addAttribute("form", toForm(ExtractionResult.unreadable()));
        model.addAttribute("formAction", "/confirm");
        model.addAttribute("unreadableNotice", true);
        return "confirm";
    }

    @PostMapping("/confirm")
    public String confirm(@Valid @ModelAttribute("form") TransactionForm form, BindingResult bindingResult,
                           Model model) {
        FormValidation.requireCategoryForExpense(form, bindingResult);
        if (bindingResult.hasErrors()) {
            log.warn("Rejected receipt confirmation due to validation errors: {}", bindingResult.getFieldErrors());
            model.addAttribute("formAction", "/confirm");
            return "confirm";
        }
        transactionService.save(TransactionType.EXPENSE, toCommand(form));
        log.info("Receipt confirmed and saved as expense: concept={}", LogSanitizer.clean(form.getConcept()));
        return "redirect:/dashboard";
    }

    private TransactionCommand toCommand(TransactionForm form) {
        return new TransactionCommand(form.getAmount(), form.getCurrency(), form.getDate(), form.getConcept(),
                form.getCategory());
    }

    private TransactionForm toForm(ExtractionResult result) {
        TransactionForm form = new TransactionForm();
        form.setType(TransactionType.EXPENSE);
        if (result.readable()) {
            form.setAmount(result.total());
            form.setCurrency(result.currency());
            form.setDate(result.date());
            form.setConcept(result.merchant());
            form.setCategory(result.category());
        }
        return form;
    }
}
