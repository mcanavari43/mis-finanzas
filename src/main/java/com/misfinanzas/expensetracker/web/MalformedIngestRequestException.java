package com.misfinanzas.expensetracker.web;

/** An ingest request that is not a valid request at all (spec R18: HTTP 400, code {@code malformed_request}). */
public class MalformedIngestRequestException extends RuntimeException {

    public MalformedIngestRequestException(String message) {
        super(message);
    }

    public MalformedIngestRequestException(String message, Throwable cause) {
        super(message, cause);
    }
}
