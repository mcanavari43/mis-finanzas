package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.domain.Transaction;
import com.misfinanzas.expensetracker.domain.TransactionType;
import org.springframework.context.MessageSource;

import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;

/**
 * The ledger's transactions as a CSV file for spreadsheets (issue #31).
 *
 * <p>RFC 4180: comma separator, CRLF line endings, and a field is quoted when it
 * holds a comma, a quote, CR or LF (embedded quotes doubled). The bytes are
 * UTF-8 with a BOM so Excel reads accents correctly.
 *
 * <p>The header and the type and installment cells use the user's language,
 * like the ledger; the values a spreadsheet computes with stay
 * locale-independent: ISO dates and plain decimal amounts with a dot
 * ({@code 1234.50}). The amount is the stored one, always positive: the type
 * column says whether it is an income or an expense. The installment cell is
 * the ledger's label ("Cuota 3 de 12") rather than "3/12", which Excel would
 * turn into a date.
 *
 * <p>Text cells starting with {@code = + - @}, a tab, CR or LF get a leading
 * {@code '} so a spreadsheet never runs a description or category name as a
 * formula (CSV injection). Dates and amounts are written by this class, never
 * typed by the user, and are left as they are.
 */
final class TransactionCsvWriter {

    static final String BOM = String.valueOf((char) 0xFEFF);
    private static final String CRLF = "\r\n";
    private static final String FORMULA_TRIGGERS = "=+-@\t\r\n";

    private final MessageSource messages;
    private final Locale locale;

    TransactionCsvWriter(MessageSource messages, Locale locale) {
        this.messages = messages;
        this.locale = locale;
    }

    byte[] write(List<Transaction> transactions) {
        StringBuilder csv = new StringBuilder(BOM);
        row(csv, text(message("ledger.date")), text(message("confirm.type")), text(message("ledger.category")),
                text(message("confirm.concept")), text(message("ledger.amount")), text(message("ledger.currency")),
                text(message("confirm.installments.legend")));
        for (Transaction tx : transactions) {
            row(csv, quote(tx.getDate().toString()),
                    text(message(tx.getType() == TransactionType.INCOME ? "confirm.type.income" : "confirm.type.expense")),
                    text(tx.getCategory() != null ? tx.getCategory().getDisplayName() : null),
                    text(tx.getConcept()),
                    quote(tx.getAmount().setScale(2, RoundingMode.HALF_UP).toPlainString()),
                    text(tx.getCurrency()),
                    text(installment(tx)));
        }
        return csv.toString().getBytes(StandardCharsets.UTF_8);
    }

    /** "Cuota 3 de 12" for an installment, nothing for a plain transaction. */
    private String installment(Transaction tx) {
        if (!tx.isInstallment()) {
            return null;
        }
        return messages.getMessage("ledger.installment.label",
                new Object[] {tx.getInstallmentNumber(), tx.getSeries().getInstallmentCount()}, locale);
    }

    private String message(String key) {
        return messages.getMessage(key, null, locale);
    }

    private static void row(StringBuilder csv, String... cells) {
        csv.append(String.join(",", cells)).append(CRLF);
    }

    /** A user-visible text cell, guarded against formula injection. */
    static String text(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        return quote(FORMULA_TRIGGERS.indexOf(value.charAt(0)) >= 0 ? "'" + value : value);
    }

    /** The field as RFC 4180 needs it: quoted only when it holds a comma, a quote, CR or LF. */
    static String quote(String value) {
        if (value.indexOf(',') < 0 && value.indexOf('"') < 0 && value.indexOf('\r') < 0 && value.indexOf('\n') < 0) {
            return value;
        }
        return '"' + value.replace("\"", "\"\"") + '"';
    }
}
