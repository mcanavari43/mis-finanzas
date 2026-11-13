package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.service.AmountParser;
import com.misfinanzas.expensetracker.service.ParsedAmount;

/**
 * The {@code amount} of an ingest request exactly as it was written, and whether it was a JSON number or a string:
 * the two read the same digits differently (see {@link AmountParser}).
 */
public record RawAmount(String text, boolean number) {

    /** @throws com.misfinanzas.expensetracker.service.AmountRejectedException when it cannot be read safely */
    public ParsedAmount parse() {
        return number ? AmountParser.parseNumberLiteral(text) : AmountParser.parseText(text);
    }
}
