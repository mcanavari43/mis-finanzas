package com.misfinanzas.expensetracker.web;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.cfg.CoercionAction;
import com.fasterxml.jackson.databind.cfg.CoercionInputShape;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.type.LogicalType;
import com.misfinanzas.expensetracker.service.IngestExpense;
import com.misfinanzas.expensetracker.service.InstallmentPlan;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;

/**
 * Turns the body and the {@code Idempotency-Key} header of an ingest request into an {@link IngestExpense}
 * (spec R13). Anything that is not a well-formed request is a {@link MalformedIngestRequestException}; an amount
 * that is well formed but cannot be read safely is left to {@code AmountRejectedException} (422).
 *
 * <p>Works on its own copy of the application's mapper: numbers are read as exact decimals, a trailing token is an
 * error, and a number or boolean is not coerced into a text field.
 */
public class IngestRequestReader {

    static final int MAX_TEXT_LENGTH = 255;
    static final int MAX_KEY_LENGTH = 100;

    private final ObjectMapper mapper;

    public IngestRequestReader(ObjectMapper objectMapper) {
        this.mapper = objectMapper.copy()
                .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
        // A number or a boolean is not a merchant name: refuse to turn one into text.
        for (CoercionInputShape shape : List.of(CoercionInputShape.Integer, CoercionInputShape.Float,
                CoercionInputShape.Boolean)) {
            mapper.coercionConfigFor(LogicalType.Textual).setCoercion(shape, CoercionAction.Fail);
        }
    }

    /**
     * @param body              the raw request body
     * @param idempotencyKeyOrNull the {@code Idempotency-Key} header, null when it was not sent
     */
    public IngestExpense read(String body, String idempotencyKeyOrNull) {
        IngestExpenseRequest request = parse(body);
        if (request == null || request.amount() == null) {
            throw new MalformedIngestRequestException("amount is required");
        }
        String merchant = request.merchant() == null ? "" : request.merchant().strip();
        if (merchant.isEmpty() || merchant.length() > MAX_TEXT_LENGTH) {
            throw new MalformedIngestRequestException("merchant must be 1 to " + MAX_TEXT_LENGTH + " characters");
        }
        String note = request.note() == null ? null : request.note().strip();
        if (note != null && note.length() > MAX_TEXT_LENGTH) {
            throw new MalformedIngestRequestException("note must be at most " + MAX_TEXT_LENGTH + " characters");
        }
        return new IngestExpense(request.amount().parse(), request.currency(), merchant, dateOf(request.date()),
                note == null || note.isEmpty() ? null : note, keyOf(idempotencyKeyOrNull));
    }

    private IngestExpenseRequest parse(String body) {
        if (body == null || body.isBlank()) {
            throw new MalformedIngestRequestException("body is required");
        }
        try {
            return mapper.readValue(body, IngestExpenseRequest.class);
        } catch (JsonProcessingException e) { // not chained: its message can echo the body
            throw new MalformedIngestRequestException("body is not a valid request");
        }
    }

    private static LocalDate dateOf(String date) {
        if (date == null) {
            return null;
        }
        try {
            LocalDate parsed = LocalDate.parse(date);
            if (parsed.getYear() < InstallmentPlan.MIN_YEAR || parsed.getYear() > InstallmentPlan.MAX_YEAR) {
                throw new MalformedIngestRequestException("date year must be between " + InstallmentPlan.MIN_YEAR
                        + " and " + InstallmentPlan.MAX_YEAR);
            }
            return parsed;
        } catch (DateTimeParseException e) {
            throw new MalformedIngestRequestException("date must be yyyy-MM-dd");
        }
    }

    private static String keyOf(String key) {
        if (key == null) {
            return null;
        }
        String stripped = key.strip();
        if (stripped.isEmpty() || stripped.length() > MAX_KEY_LENGTH) {
            throw new MalformedIngestRequestException("Idempotency-Key must be 1 to " + MAX_KEY_LENGTH + " characters");
        }
        return stripped;
    }
}
