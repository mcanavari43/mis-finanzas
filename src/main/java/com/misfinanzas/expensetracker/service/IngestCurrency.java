package com.misfinanzas.expensetracker.service;

import java.time.ZoneId;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The currency of an ingested expense (spec R13/R14), in this order: the explicit {@code currency} field, a
 * symbol or code in the amount text, then {@link DefaultCurrency#resolve} for the user's preference and the token's
 * zone. Pure, no I/O, like {@link DefaultCurrency}. Nothing is ever converted.
 */
public final class IngestCurrency {

    // Currencies a bare "$" may denote (spec R14). Not derived from DefaultCurrency.CHOICES.
    static final Set<String> DOLLAR_SIGN = Set.of("ARS", "USD", "CLP", "UYU", "MXN");

    private static final Pattern ISO_CODE = Pattern.compile("[A-Z]{3}");

    private IngestCurrency() {
    }

    /**
     * @param parsed       the amount read from the request
     * @param explicitOrNull the {@code currency} field; null or blank counts as absent
     * @param preferenceOrNull the user's stored default currency, null for "automatic"
     * @param zone         the token's zone (or the application default)
     * @throws AmountRejectedException {@code invalid_currency} for a code that is not a real currency or that
     *                                 contradicts the amount text; {@code ambiguous_amount} for a bare {@code $}
     *                                 when the default is not a dollar-sign currency
     */
    public static String resolve(ParsedAmount parsed, String explicitOrNull, String preferenceOrNull, ZoneId zone) {
        String fromText = parsed.currencyOrNull();
        if (explicitOrNull != null && !explicitOrNull.isBlank()) {
            String explicit = explicitOrNull.strip().toUpperCase(Locale.ROOT);
            if (!ISO_CODE.matcher(explicit).matches()) {
                throw new AmountRejectedException(AmountRejectedException.INVALID_CURRENCY,
                        "The currency must be a three-letter ISO 4217 code");
            }
            AmountParser.requireRealCurrency(explicit);
            if (fromText != null && !fromText.equals(explicit)) {
                throw new AmountRejectedException(AmountRejectedException.INVALID_CURRENCY,
                        "The currency in the amount contradicts the currency field");
            }
            return explicit;
        }
        if (fromText != null) {
            return fromText;
        }
        String fallback = DefaultCurrency.resolve(preferenceOrNull, zone);
        if (parsed.dollarAmbiguous() && !DOLLAR_SIGN.contains(fallback)) {
            throw new AmountRejectedException(AmountRejectedException.AMBIGUOUS_AMOUNT,
                    "A bare $ does not say which currency it means; send a currency");
        }
        return fallback;
    }
}
