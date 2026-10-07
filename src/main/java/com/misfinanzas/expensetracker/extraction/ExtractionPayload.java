package com.misfinanzas.expensetracker.extraction;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * Provider-neutral JSON payload every vision adapter asks its model to reply
 * with, plus the prompt that requests it and the mapping to
 * {@link ExtractionResult}. Shared so all adapters extract exactly the same
 * fields with the same defaults and confidence threshold.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
record ExtractionPayload(
        String merchant,
        String total,
        String date,
        String category,
        String currency,
        Double confidence) {

    static final double READABLE_CONFIDENCE_THRESHOLD = 0.5;
    private static final String DEFAULT_CURRENCY = "EUR";

    static String prompt(List<String> knownCategories) {
        return "You are extracting structured data from a receipt photo. Reply with ONLY a JSON "
                + "object (no prose, no markdown fences) with exactly these fields: "
                + "\"merchant\" (string), \"total\" (decimal string), \"date\" (ISO yyyy-MM-dd string), "
                + "\"category\" (string - prefer reusing one of the known categories below when it fits), "
                + "\"currency\" (ISO 4217 code, default \"EUR\" if not visible), "
                + "\"confidence\" (number 0.0-1.0, how confident you are the photo was readable). "
                + "Known categories: " + knownCategories;
    }

    double confidenceOrZero() {
        return confidence != null ? confidence : 0.0;
    }

    boolean isReadable() {
        return confidenceOrZero() >= READABLE_CONFIDENCE_THRESHOLD;
    }

    /**
     * @throws NumberFormatException if {@code total} is not a decimal
     * @throws java.time.format.DateTimeParseException if {@code date} is not ISO
     */
    ExtractionResult toReadableResult() {
        return new ExtractionResult(
                merchant,
                total != null ? new BigDecimal(total) : null,
                date != null ? LocalDate.parse(date) : null,
                category,
                currency != null ? currency : DEFAULT_CURRENCY,
                confidenceOrZero(),
                true);
    }
}
