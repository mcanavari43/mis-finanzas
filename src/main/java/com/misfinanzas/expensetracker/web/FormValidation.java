package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.domain.TransactionType;
import com.misfinanzas.expensetracker.service.InstallmentPlan;
import org.springframework.validation.BindingResult;

/**
 * Manual validation rule shared by {@link TransactionController} and
 * {@link ReceiptController}: category is required for EXPENSE only, which
 * plain Bean Validation cannot express conditionally on another field's
 * value.
 */
final class FormValidation {

    private FormValidation() {
    }

    static void requireCategoryForExpense(TransactionForm form, BindingResult bindingResult) {
        if (form.getType() == TransactionType.EXPENSE && form.getCategoryId() == null && !form.hasNewCategory()
                && !bindingResult.hasFieldErrors("categoryId")) {
            bindingResult.rejectValue("categoryId", "category.required", "Category is required for an expense");
        }
    }

    /**
     * When the form asks to pay in installments: only an expense can, the count must be between
     * {@link InstallmentPlan#MIN_COUNT} and {@link InstallmentPlan#MAX_COUNT}, and the total must give every
     * installment at least one cent. Every installment must fall within the years the ledger shows
     * ({@link PeriodResolver#MIN_YEAR}-{@link PeriodResolver#MAX_YEAR}). Nothing is checked when the option is off.
     */
    static void requireValidInstallments(TransactionForm form, BindingResult bindingResult) {
        if (!form.isInstallments()) {
            return;
        }
        if (form.getType() != TransactionType.EXPENSE) {
            bindingResult.rejectValue("installments", "installments.expenseOnly",
                    "Only an expense can be paid in installments");
            return;
        }
        if (bindingResult.hasFieldErrors("installmentCount")) {
            return;
        }
        Integer count = form.getInstallmentCount();
        if (count == null) {
            bindingResult.rejectValue("installmentCount", "installments.count.required",
                    "The number of installments is required");
        } else if (!InstallmentPlan.isValidCount(count)) {
            bindingResult.rejectValue("installmentCount", "installments.count.range",
                    new Object[] {InstallmentPlan.MIN_COUNT, InstallmentPlan.MAX_COUNT},
                    "The number of installments must be between 2 and 60");
        } else if (form.getAmount() != null && form.getAmount().signum() > 0
                && !InstallmentPlan.isSplittable(form.getAmount(), count)) {
            bindingResult.rejectValue("installmentCount", "installments.amount.tooSmall",
                    "The amount is too small for that many installments");
        } else if (!bindingResult.hasFieldErrors("installmentStart") && !bindingResult.hasFieldErrors("date")
                && form.getDate() != null
                && !InstallmentPlan.isWithinYears(form.getDate(), form.getInstallmentStart(), count)) {
            // Years as text: MessageFormat would group them ("1.900" in Spanish).
            bindingResult.rejectValue("installmentStart", "installments.start.range",
                    new Object[] {String.valueOf(PeriodResolver.MIN_YEAR), String.valueOf(PeriodResolver.MAX_YEAR)},
                    "Every installment must fall between 1900 and 2200");
        }
    }
}
