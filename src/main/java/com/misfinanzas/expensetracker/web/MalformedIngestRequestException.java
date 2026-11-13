package com.misfinanzas.expensetracker.web;

/**
 * An ingest request that is not a valid request at all (spec R18: HTTP 400, code {@code malformed_request}). The
 * message is fixed text and there is no cause on purpose: a parser message can echo the request body.
 */
public class MalformedIngestRequestException extends RuntimeException {

    public static final String MALFORMED_REQUEST = "malformed_request";

    public String getCode() {
        return MALFORMED_REQUEST;
    }

    public MalformedIngestRequestException(String message) {
        super(message);
    }
}
