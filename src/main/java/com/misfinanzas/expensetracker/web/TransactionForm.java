package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.domain.Transaction;
import com.misfinanzas.expensetracker.domain.TransactionType;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import org.springframework.format.annotation.DateTimeFormat;

import java.math.BigDecimal;
import java.time.LocalDate;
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
 * <p>{@code currency} is trimmed and upper-cased on binding, then must be
 * exactly three letters (ISO 4217 shape) so it fits the 3-char column
 * instead of failing at the database with a 500. Its localized message is
 * resolved from the {@code Pattern.currency} key.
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

    @NotBlank
    private String concept;

    private String category;

    public static TransactionForm fromTransaction(Transaction transaction) {
        TransactionForm form = new TransactionForm();
        form.setType(transaction.getType());
        form.setAmount(transaction.getAmount());
        form.setCurrency(transaction.getCurrency());
        form.setDate(transaction.getDate());
        form.setConcept(transaction.getConcept());
        form.setCategory(transaction.getCategory() != null ? transaction.getCategory().getDisplayName() : null);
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

    public String getCategory() {
        return category;
    }

    public void setCategory(String category) {
        this.category = category;
    }
}
