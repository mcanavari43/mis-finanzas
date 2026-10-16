package com.misfinanzas.expensetracker.web;

import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.servlet.resource.NoResourceFoundException;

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
 * {@link DataIntegrityViolationException} comes from a write the database
 * rejects (constraint or column-size violation) that slipped past form
 * validation; it maps to 409 with a generic message rather than a 500.
 */
@ControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    private final ObjectProvider<TonePreferenceResolver> toneResolver;

    public GlobalExceptionHandler(ObjectProvider<TonePreferenceResolver> toneResolver) {
        this.toneResolver = toneResolver;
    }

    @ExceptionHandler(NoSuchElementException.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public String handleNotFound(NoSuchElementException ex, Model model, HttpServletRequest request) {
        log.warn("Resource not found: {}", ex.getMessage());
        return notFound(model, request);
    }

    // Unmapped paths (typos, bots probing): same localized page as a missing
    // transaction. The path is request-controlled and noisy, so it isn't logged.
    @ExceptionHandler(NoResourceFoundException.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public String handleNoResource(NoResourceFoundException ex, Model model, HttpServletRequest request) {
        log.debug("No handler or static resource for request");
        return notFound(model, request);
    }

    /**
     * The "not found" page speaks in the visitor's tone. An exception handler's model gets none of the
     * {@code @ModelAttribute}s of {@link AppChromeAdvice}, so the tone is resolved here the same way.
     */
    private String notFound(Model model, HttpServletRequest request) {
        model.addAttribute("errorMessageKey", "error.notFound");
        model.addAttribute("tone", toneResolver.getIfAvailable(CookieTonePreferenceResolver::new).resolve(request));
        return "error";
    }

    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public String handleBadRequest(IllegalArgumentException ex, Model model) {
        log.warn("Bad request: {}", ex.getMessage());
        model.addAttribute("errorMessageKey", "error.badRequest");
        return "error";
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    public String handleDataIntegrityViolation(DataIntegrityViolationException ex, Model model) {
        // Most specific cause only: the full message can echo submitted values.
        log.warn("Rejected write due to data integrity violation: {}", ex.getMostSpecificCause().getClass().getName());
        model.addAttribute("errorMessageKey", "error.dataIntegrity");
        return "error";
    }
}
