package com.misfinanzas.expensetracker.web;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;

/**
 * The JSON body of {@code POST /api/ingest/expenses}. Unknown fields (an owner, an account...) are ignored; the
 * date stays text so {@link IngestRequestReader} can answer a bad one with its own error.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record IngestExpenseRequest(
        @JsonDeserialize(using = RawAmountDeserializer.class) RawAmount amount,
        String currency,
        String merchant,
        String date,
        String note) {
}
