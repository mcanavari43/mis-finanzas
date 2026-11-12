package com.misfinanzas.expensetracker.security;

/**
 * An ingest request body grew past the limit while it was being read (spec R18: HTTP 413). Unchecked, so it can
 * surface from any stream or reader the message converters use; the error resolver finds it in the cause chain.
 */
public class IngestPayloadTooLargeException extends RuntimeException {

    public IngestPayloadTooLargeException() {
        super("The request body is too large");
    }
}
