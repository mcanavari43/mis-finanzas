package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.domain.TransactionType;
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
}
