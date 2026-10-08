package com.misfinanzas.expensetracker.extraction;

/**
 * A model answered but its reply cannot be used (no candidates or choices, a
 * blocked prompt, a truncated or non-JSON answer). Specific to that model,
 * so {@link ModelFallbackExecutor} moves on to the next one.
 */
class ModelResponseException extends RuntimeException {

    ModelResponseException(String message) {
        super(message);
    }

    ModelResponseException(String message, Throwable cause) {
        super(message, cause);
    }
}
