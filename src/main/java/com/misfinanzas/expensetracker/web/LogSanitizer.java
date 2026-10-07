package com.misfinanzas.expensetracker.web;

/**
 * Makes request-controlled values (headers, query parameters, form fields)
 * safe to log: control characters, including CR/LF and Unicode line
 * separators, are replaced so a value can never forge extra log lines, and
 * long values are truncated.
 */
final class LogSanitizer {

    static final int MAX_LENGTH = 200;
    private static final String TRUNCATION_MARK = "...";

    private LogSanitizer() {
    }

    static String clean(String value) {
        if (value == null) {
            return "null";
        }
        StringBuilder cleaned = new StringBuilder(Math.min(value.length(), MAX_LENGTH));
        for (int i = 0; i < value.length() && cleaned.length() < MAX_LENGTH; i++) {
            char c = value.charAt(i);
            boolean unsafe = Character.isISOControl(c) || c == ' ' || c == ' '
                    || Character.getType(c) == Character.FORMAT;
            cleaned.append(unsafe ? '?' : c);
        }
        if (value.length() > MAX_LENGTH) {
            cleaned.append(TRUNCATION_MARK);
        }
        return cleaned.toString();
    }
}
