package com.misfinanzas.expensetracker.web;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;

import java.io.IOException;

/**
 * Keeps the amount as the client wrote it. A JSON number is taken from {@code getText()}, the literal, so no
 * double or normalized decimal is built: {@code 12.500} stays {@code "12.500"} and {@code 1e2} stays {@code "1e2"}
 * for the parser to judge. Any other JSON type is a mismatched input (HTTP 400).
 */
public class RawAmountDeserializer extends JsonDeserializer<RawAmount> {

    @Override
    public RawAmount deserialize(JsonParser parser, DeserializationContext context) throws IOException {
        return switch (parser.currentToken()) {
            case VALUE_NUMBER_INT, VALUE_NUMBER_FLOAT -> new RawAmount(parser.getText(), true);
            case VALUE_STRING -> new RawAmount(parser.getText(), false);
            default -> (RawAmount) context.handleUnexpectedToken(RawAmount.class, parser);
        };
    }
}
