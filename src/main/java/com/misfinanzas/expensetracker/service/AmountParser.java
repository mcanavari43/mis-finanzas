package com.misfinanzas.expensetracker.service;

import java.math.BigDecimal;
import java.util.Currency;
import java.util.regex.Pattern;

/**
 * Reads the amount of an ingest request (spec R14). Pure, and strict on purpose: an amount that could mean two
 * things is rejected, never guessed, and nothing is ever converted between currencies.
 *
 * <p>Two entry points because a dot means different things in text and in JSON. In text (es and it both write
 * {@code .} for thousands and {@code ,} for decimals) a dot followed by exactly three digits is a thousands
 * separator: {@code "12.500"} is 12500.00, while a comma followed by three digits stays ambiguous. In a JSON
 * number the dot is always a decimal point: {@code 12.500} is 12.50.
 */
public final class AmountParser {

    static final int MAX_LENGTH = 64;
    static final BigDecimal CEILING = new BigDecimal("9999999999.99");

    private static final Pattern PLAIN_DIGITS = Pattern.compile("[1-9]\\d*");
    private static final Pattern DECIMAL_INTEGER = Pattern.compile("0|[1-9]\\d*");
    private static final Pattern FIRST_GROUP = Pattern.compile("[1-9]\\d{0,2}");
    private static final Pattern NUMBER_LITERAL = Pattern.compile("\\d+(\\.\\d+)?");
    private static final Pattern NUMBER_CHARACTERS = Pattern.compile("[0-9.,]+");
    private static final Pattern ISO_CODE = Pattern.compile("[A-Z]{3}");

    private AmountParser() {
    }

    /** Reads an amount sent as text: digits with optional separators and at most one currency symbol or code. */
    public static ParsedAmount parseText(String raw) {
        if (raw == null || raw.length() > MAX_LENGTH) {
            throw invalid();
        }
        String text = trim(raw);
        String token = leadingToken(text);
        if (token != null) {
            text = trim(text.substring(token.length()));
        } else {
            token = trailingToken(text);
            if (token != null) {
                text = trim(text.substring(0, text.length() - token.length()));
            }
        }
        boolean dollar = "$".equals(token);
        String currency = token == null || dollar ? null : currencyOf(token);
        if (!NUMBER_CHARACTERS.matcher(text).matches()) {
            throw invalid();
        }
        return new ParsedAmount(finish(readDigits(text)), currency, dollar);
    }

    /**
     * Reads the literal of a JSON number exactly as it was written. A trailing zero past the second decimal is
     * harmless ({@code 12.500} is 12.50); a real third decimal is not ({@code 1.005}); an exponent never is.
     */
    public static ParsedAmount parseNumberLiteral(String literal) {
        if (literal == null || literal.length() > MAX_LENGTH || !NUMBER_LITERAL.matcher(literal).matches()) {
            throw invalid();
        }
        BigDecimal value = new BigDecimal(literal).stripTrailingZeros();
        if (value.scale() < 0) {
            value = value.setScale(0);
        }
        return new ParsedAmount(finish(value), null, false);
    }

    /** Rejects a code that is not a real currency: unknown to the JDK or one of its pseudo-currencies (XXX, XTS...). */
    static String requireRealCurrency(String code) {
        boolean real;
        try {
            real = Currency.getInstance(code).getDefaultFractionDigits() >= 0;
        } catch (IllegalArgumentException e) {
            real = false;
        }
        if (!real) {
            throw new AmountRejectedException(AmountRejectedException.INVALID_CURRENCY, "Unknown currency " + code);
        }
        return code;
    }

    private static BigDecimal readDigits(String s) {
        int dots = count(s, '.');
        int commas = count(s, ',');
        if (dots == 0 && commas == 0) {
            if (!PLAIN_DIGITS.matcher(s).matches()) {
                throw invalid();
            }
            return new BigDecimal(s);
        }
        if (dots > 0 && commas > 0) {
            return bothSeparators(s);
        }
        char separator = dots > 0 ? '.' : ',';
        return dots + commas == 1 ? oneSeparator(s, separator) : groupedIntegers(s, separator);
    }

    /** {@code 1.234,56} or {@code 1,234.56}: the last separator is the decimal one, the other only groups. */
    private static BigDecimal bothSeparators(String s) {
        int cut = Math.max(s.lastIndexOf('.'), s.lastIndexOf(','));
        String decimals = s.substring(cut + 1);
        String integer = s.substring(0, cut);
        char grouping = s.charAt(cut) == '.' ? ',' : '.';
        if (decimals.isEmpty() || decimals.length() > 2 || !isGrouped(integer, grouping)) {
            throw invalid();
        }
        return new BigDecimal(integer.replace(String.valueOf(grouping), "") + "." + decimals);
    }

    private static BigDecimal oneSeparator(String s, char separator) {
        int cut = s.indexOf(separator);
        String integer = s.substring(0, cut);
        String tail = s.substring(cut + 1);
        if (tail.length() == 1 || tail.length() == 2) {
            if (!DECIMAL_INTEGER.matcher(integer).matches()) {
                throw invalid();
            }
            return new BigDecimal(integer + "." + tail);
        }
        if (tail.length() == 3 && FIRST_GROUP.matcher(integer).matches()) {
            if (separator == ',') {
                throw ambiguous();
            }
            return new BigDecimal(integer + tail);
        }
        throw invalid();
    }

    private static BigDecimal groupedIntegers(String s, char separator) {
        if (!isGrouped(s, separator)) {
            throw invalid();
        }
        if (separator == ',') {
            throw ambiguous();
        }
        return new BigDecimal(s.replace(".", ""));
    }

    /** One to three digits without a leading zero, then groups of exactly three, split by {@code separator}. */
    private static boolean isGrouped(String s, char separator) {
        String[] groups = s.split(Pattern.quote(String.valueOf(separator)), -1);
        if (!FIRST_GROUP.matcher(groups[0]).matches()) {
            return false;
        }
        for (int i = 1; i < groups.length; i++) {
            if (groups[i].length() != 3 || !groups[i].chars().allMatch(Character::isDigit)) {
                return false;
            }
        }
        return true;
    }

    private static BigDecimal finish(BigDecimal value) {
        if (value.signum() <= 0 || value.scale() > 2 || value.compareTo(CEILING) > 0) {
            throw invalid();
        }
        return value.setScale(2);
    }

    private static String leadingToken(String text) {
        if (text.startsWith("US$")) {
            return "US$";
        }
        if (text.startsWith("€") || text.startsWith("£") || text.startsWith("$")) {
            return text.substring(0, 1);
        }
        return text.length() > 3 && ISO_CODE.matcher(text.substring(0, 3)).matches() ? text.substring(0, 3) : null;
    }

    private static String trailingToken(String text) {
        if (text.endsWith("US$")) {
            return "US$";
        }
        if (text.endsWith("€") || text.endsWith("£") || text.endsWith("$")) {
            return text.substring(text.length() - 1);
        }
        int start = text.length() - 3;
        return start > 0 && ISO_CODE.matcher(text.substring(start)).matches() ? text.substring(start) : null;
    }

    private static String currencyOf(String token) {
        return switch (token) {
            case "€" -> "EUR";
            case "£" -> "GBP";
            case "US$" -> "USD";
            default -> requireRealCurrency(token);
        };
    }

    /** Whitespace as people type it, plus the no-break spaces that formatted numbers carry. */
    private static String trim(String s) {
        int start = 0;
        int end = s.length();
        while (start < end && isSpace(s.charAt(start))) {
            start++;
        }
        while (end > start && isSpace(s.charAt(end - 1))) {
            end--;
        }
        return s.substring(start, end);
    }

    private static boolean isSpace(char c) {
        return Character.isWhitespace(c) || c == ' ' || c == ' ';
    }

    private static int count(String s, char c) {
        return (int) s.chars().filter(ch -> ch == c).count();
    }

    private static AmountRejectedException invalid() {
        return new AmountRejectedException(AmountRejectedException.INVALID_AMOUNT, "The amount cannot be read");
    }

    private static AmountRejectedException ambiguous() {
        return new AmountRejectedException(AmountRejectedException.AMBIGUOUS_AMOUNT,
                "Comma-separated digits could be thousands or decimals");
    }
}
