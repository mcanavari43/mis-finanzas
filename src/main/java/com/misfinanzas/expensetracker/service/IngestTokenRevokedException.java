package com.misfinanzas.expensetracker.service;

/**
 * The token that authenticated a request was revoked, or its owner removed or disabled, before the expense was
 * written (spec R11). Answered as the same 401 as any other authentication failure.
 */
public class IngestTokenRevokedException extends RuntimeException {

    public IngestTokenRevokedException() {
        super("The ingest token is no longer valid");
    }
}
