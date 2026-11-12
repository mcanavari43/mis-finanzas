package com.misfinanzas.expensetracker.security;

/**
 * An ingest request body grew past the limit while it was being read (spec R18: HTTP 413). Unchecked, so it can
 * surface from any stream or reader the message converters use; the error resolver and the bearer filter find it in the cause chain.
 */
public class IngestPayloadTooLargeException extends RuntimeException {

    public IngestPayloadTooLargeException() {
        super("The request body is too large");
    }

    /** True when {@code error} is, or was caused by, an oversized body. */
    public static boolean isIn(Throwable error) {
        for (Throwable current = error; current != null; current = current.getCause()) {
            if (current instanceof IngestPayloadTooLargeException) {
                return true;
            }
            if (current.getCause() == current) {
                break;
            }
        }
        return false;
    }
}
