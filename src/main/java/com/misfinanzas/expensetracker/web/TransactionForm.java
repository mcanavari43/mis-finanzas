package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.domain.Transaction;
import com.misfinanzas.expensetracker.domain.TransactionType;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * Form-backing bean shared by the receipt-confirm, manual-entry, and edit
 * views (all rendered by {@code confirm.html}). A plain JavaBean (no-arg
 * constructor + setters) so Thymeleaf/Spring MVC data binding via
 * {@code th:object}/{@code @ModelAttribute} works without extra converters.
 */
public class TransactionForm {

    private TransactionType type = TransactionType.EXPENSE;
    private BigDecimal amount;
    private String currency = "EUR";
    private LocalDate date;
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
        this.currency = currency;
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
