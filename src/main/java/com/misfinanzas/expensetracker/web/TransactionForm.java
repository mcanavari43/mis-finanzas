package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.domain.Transaction;
import com.misfinanzas.expensetracker.domain.TransactionType;
import com.misfinanzas.expensetracker.service.TransactionCommand;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.format.annotation.DateTimeFormat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.Locale;

/**
 * Form-backing bean shared by the receipt-confirm, manual-entry, and edit
 * views (all rendered by {@code confirm.html}). A plain JavaBean (no-arg
 * constructor + setters) so Thymeleaf/Spring MVC data binding via
 * {@code th:object}/{@code @ModelAttribute} works without extra converters.
 *
 * <p>Bean Validation covers the fields that apply regardless of
 * {@code type}. Category is only required for EXPENSE, which plain Bean
 * Validation cannot express conditionally on another field's value, so the
 * controllers check it manually after these annotations pass.
 *
 * <p>The category is either {@code categoryId}, picked from the user's
 * categories, or {@code newCategory}, the name of a category to create (or to
 * reuse, when it normalizes to an existing one). A non-blank new name wins.
 *
 * <p>{@code currency} is trimmed and upper-cased on binding, then must be
 * exactly three letters (ISO 4217 shape) so it fits the 3-char column
 * instead of failing at the database with a 500. Its localized message is
 * resolved from the {@code Pattern.currency} key.
 *
 * <p>A new expense can be paid in installments: {@code installments} turns it
 * on, {@code installmentCount} is the number of monthly installments and the
 * optional {@code installmentStart} the month of the first one (bound from the
 * {@code yyyy-MM} value of {@code <input type="month">}). They only apply when
 * creating; the controller checks them (see {@link FormValidation}).
 */
public class TransactionForm {

    private TransactionType type = TransactionType.EXPENSE;

    @NotNull
    @Positive
    private BigDecimal amount;

    @NotNull
    @Pattern(regexp = "[A-Z]{3}")
    private String currency = "EUR";

    // ISO (yyyy-MM-dd) is the only value format <input type="date"> accepts;
    // without it the locale's short style is rendered and the browser drops it.
    @NotNull
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
    private LocalDate date;

    // Optional: a missing description is stored as an empty string (see TransactionCommand).
    @Size(max = 255)
    private String concept;

    private Long categoryId;

    @Size(max = 255)
    private String newCategory;

    // Set when a receipt scan found no description; posted back in a hidden field so the hint survives a
    // re-render after a validation error. It only toggles a hint, so a tampered value is harmless.
    private boolean conceptMissing;

    private boolean installments;

    private Integer installmentCount;

    private YearMonth installmentStart;

    public static TransactionForm fromTransaction(Transaction transaction) {
        TransactionForm form = new TransactionForm();
        form.setType(transaction.getType());
        form.setAmount(transaction.getAmount());
        form.setCurrency(transaction.getCurrency());
        form.setDate(transaction.getDate());
        form.setConcept(transaction.getConcept());
        form.setCategoryId(transaction.getCategory() != null ? transaction.getCategory().getId() : null);
        return form;
    }

    public TransactionType getType() {
        return type;
    }

    public void setType(TransactionType type) {
        this.type = type;
    }

    public BigDecimal getAmount() {
        return amount;
    }

    public void setAmount(BigDecimal amount) {
        this.amount = amount;
    }

    public String getCurrency() {
        return currency;
    }

    public void setCurrency(String currency) {
        this.currency = currency == null ? null : currency.trim().toUpperCase(Locale.ROOT);
    }

    public LocalDate getDate() {
        return date;
    }

    public void setDate(LocalDate date) {
        this.date = date;
    }

    public String getConcept() {
        return concept;
    }

    public void setConcept(String concept) {
        this.concept = concept;
    }

    public Long getCategoryId() {
        return categoryId;
    }

    public void setCategoryId(Long categoryId) {
        this.categoryId = categoryId;
    }

    public String getNewCategory() {
        return newCategory;
    }

    /** The text "null" (any case) is a stringified missing value, so it counts as no new category. */
    public void setNewCategory(String newCategory) {
        this.newCategory = TransactionCommand.isLiteralNull(newCategory) ? "" : newCategory;
    }

    public boolean isConceptMissing() {
        return conceptMissing;
    }

    public void setConceptMissing(boolean conceptMissing) {
        this.conceptMissing = conceptMissing;
    }

    public boolean isInstallments() {
        return installments;
    }

    public void setInstallments(boolean installments) {
        this.installments = installments;
    }

    public Integer getInstallmentCount() {
        return installmentCount;
    }

    public void setInstallmentCount(Integer installmentCount) {
        this.installmentCount = installmentCount;
    }

    public YearMonth getInstallmentStart() {
        return installmentStart;
    }

    public void setInstallmentStart(YearMonth installmentStart) {
        this.installmentStart = installmentStart;
    }

    /** The "no description on the receipt" hint shows while the scan had none and the field is still empty. */
    public boolean showConceptMissingNotice() {
        return conceptMissing && (concept == null || concept.isBlank());
    }

    /** True when the form names a category to create rather than an existing one. */
    public boolean hasNewCategory() {
        return newCategory != null && !newCategory.isBlank();
    }
}
