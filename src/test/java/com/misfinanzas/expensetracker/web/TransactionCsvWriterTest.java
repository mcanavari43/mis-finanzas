package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.domain.Transaction;
import com.misfinanzas.expensetracker.domain.TransactionSeries;
import com.misfinanzas.expensetracker.domain.TransactionType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.support.ResourceBundleMessageSource;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

class TransactionCsvWriterTest {

    private static final Locale SPANISH = Locale.forLanguageTag("es");
    private static final String HEADER = TransactionCsvWriter.BOM + "Fecha;Tipo;Categoría;Descripción;Importe;Moneda;Cuotas\r\n";

    private final ResourceBundleMessageSource messages = messages();

    @Test
    void startsWithTheUtf8Bom_andALocalizedHeader() {
        byte[] csv = write(SPANISH, List.of());

        assertThat(Arrays.copyOfRange(csv, 0, 3)).containsExactly(0xEF, 0xBB, 0xBF);
        assertThat(new String(csv, StandardCharsets.UTF_8)).isEqualTo(HEADER);
    }

    @Test
    void writesOneCrlfRowPerTransaction_withIsoDatesAndPlainDecimalAmounts_inExcelsSpanishConvention() {
        Transaction expense = new Transaction(1L, TransactionType.EXPENSE, new BigDecimal("1234.5"), "EUR",
                LocalDate.of(2026, 10, 3), "Mercadona", new Category(1L, "Supermercado", "supermercado"));
        Transaction income = new Transaction(1L, TransactionType.INCOME, new BigDecimal("2400.00"), "USD",
                LocalDate.of(2026, 10, 1), "", null);

        assertThat(csv(SPANISH, expense, income)).isEqualTo(HEADER
                + "2026-10-03;Gasto;Supermercado;Mercadona;1234,50;EUR;\r\n"
                + "2026-10-01;Ingreso;;;2400,00;USD;\r\n");
    }

    @Test
    void usesCommasAndADotDecimal_whereTheLanguageWritesDecimalsWithADot() {
        Transaction expense = new Transaction(1L, TransactionType.EXPENSE, new BigDecimal("1234.5"), "EUR",
                LocalDate.of(2026, 10, 3), "Mercadona", new Category(1L, "Supermercado", "supermercado"));

        assertThat(csv(Locale.ENGLISH, expense)).endsWith("\r\n2026-10-03,Gasto,Supermercado,Mercadona,1234.50,EUR,\r\n");
    }

    @Test
    void writesTheInstallmentLabel_notASlashExcelWouldReadAsADate() {
        TransactionSeries series = TransactionSeries.installments(1L, new BigDecimal("1200.00"), 12,
                LocalDate.of(2026, 8, 1));
        Transaction third = new Transaction(1L, TransactionType.EXPENSE, new BigDecimal("100.00"), "EUR",
                LocalDate.of(2026, 10, 1), "Notebook", new Category(1L, "Tecnología", "tecnologia"), series, 3);

        assertThat(csv(SPANISH, third)).endsWith("2026-10-01;Gasto;Tecnología;Notebook;100,00;EUR;Cuota 3 de 12\r\n");
        assertThat(csv(Locale.ITALIAN, third)).startsWith(TransactionCsvWriter.BOM + "Data;Tipo;Categoria;Descrizione;Importo;Valuta;Rate\r\n")
                .endsWith(";Spesa;Tecnología;Notebook;100,00;EUR;Rata 3 di 12\r\n");
    }

    @Test
    void quotesFieldsWithCommasQuotesAndLineBreaks_doublingEmbeddedQuotes() {
        Transaction tx = new Transaction(1L, TransactionType.EXPENSE, new BigDecimal("9.99"), "EUR",
                LocalDate.of(2026, 10, 2), "Cena \"La Esquina\", con amigos\r\nsegunda línea",
                new Category(1L, "Ocio, salidas", "ocio salidas"));

        assertThat(csv(SPANISH, tx)).endsWith(
                "2026-10-02;Gasto;\"Ocio, salidas\";\"Cena \"\"La Esquina\"\", con amigos\r\nsegunda línea\";9,99;EUR;\r\n");
    }

    @ParameterizedTest
    @ValueSource(strings = {"=HYPERLINK(\"http://x\")", "+1+2", "-2+3", "@SUM(A1)", "\tcmd", "\rcmd", "\ncmd"})
    void prefixesAQuote_toTextCellsThatASpreadsheetWouldRunAsAFormula(String concept) {
        assertThat(TransactionCsvWriter.text(concept)).isEqualTo(TransactionCsvWriter.quote("'" + concept));
    }

    @Test
    void guardsCategoryNamesToo_butNotTheAmount() {
        Transaction tx = new Transaction(1L, TransactionType.EXPENSE, new BigDecimal("-5.00"), "EUR",
                LocalDate.of(2026, 10, 2), "=1+1", new Category(1L, "@Ocio", "ocio"));

        assertThat(csv(SPANISH, tx)).endsWith(";Gasto;'@Ocio;'=1+1;-5,00;EUR;\r\n");
    }

    @Test
    void leavesOrdinaryTextUntouched() {
        assertThat(TransactionCsvWriter.text("Café a 3 = 1,50?")).isEqualTo("\"Café a 3 = 1,50?\"");
        assertThat(TransactionCsvWriter.text("Pan; leche")).isEqualTo("\"Pan; leche\"");
        assertThat(TransactionCsvWriter.text("Mercadona")).isEqualTo("Mercadona");
        assertThat(TransactionCsvWriter.text("")).isEmpty();
        assertThat(TransactionCsvWriter.text(null)).isEmpty();
    }

    private String csv(Locale locale, Transaction... transactions) {
        return new String(write(locale, List.of(transactions)), StandardCharsets.UTF_8);
    }

    private byte[] write(Locale locale, List<Transaction> transactions) {
        return new TransactionCsvWriter(messages, locale).write(transactions);
    }

    private static ResourceBundleMessageSource messages() {
        ResourceBundleMessageSource messages = new ResourceBundleMessageSource();
        messages.setBasename("messages");
        messages.setDefaultEncoding("UTF-8");
        messages.setFallbackToSystemLocale(false);
        return messages;
    }
}
