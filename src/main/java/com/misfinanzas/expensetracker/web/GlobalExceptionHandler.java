package com.misfinanzas.expensetracker.web;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;

import java.util.NoSuchElementException;

/**
 * Maps exceptions that can still escape the controller layer to a clean,
 * localized error view instead of Spring Boot's default whitelabel page.
 *
 * <p>{@link NoSuchElementException} comes from operating on a transaction id
 * that does not exist ({@link com.misfinanzas.expensetracker.service.TransactionService}).
 * {@link IllegalArgumentException} comes from the service layer's category
 * guard (e.g. saving an expense with no category, bypassing the form's own
 * validation).
 */
@ControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(NoSuchElementException.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public String handleNotFound(NoSuchElementException ex, Model model) {
        log.warn("Resource not found: {}", ex.getMessage());
        model.addAttribute("errorMessageKey", "error.notFound");
        return "error";
    }

    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public String handleBadRequest(IllegalArgumentException ex, Model model) {
        log.warn("Bad request: {}", ex.getMessage());
        model.addAttribute("errorMessageKey", "error.badRequest");
        return "error";
    }
}
