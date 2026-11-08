package com.misfinanzas.expensetracker.service;

/**
 * An ingest amount or currency that cannot be accepted without guessing (spec R14). The {@code code} is the error
 * code of the 422 response.
 */
public class AmountRejectedException extends RuntimeException {

    public static final String INVALID_AMOUNT = "invalid_amount";
    public static final String AMBIGUOUS_AMOUNT = "ambiguous_amount";
    public static final String INVALID_CURRENCY = "invalid_currency";

    private final String code;

    public AmountRejectedException(String code, String message) {
        super(message);
        this.code = code;
    }

    public String getCode() {
        return code;
    }
}
