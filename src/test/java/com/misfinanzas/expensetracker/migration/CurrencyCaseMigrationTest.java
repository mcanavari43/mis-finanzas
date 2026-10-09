package com.misfinanzas.expensetracker.migration;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Runs the real migrations on a throwaway in-memory H2 database: V1 first,
 * then legacy rows are inserted, then V2 must normalize their currency.
 */
class CurrencyCaseMigrationTest {

    private static final String URL = "jdbc:h2:mem:CurrencyCaseMigrationTest;DB_CLOSE_DELAY=-1";

    @Test
    void v2_uppercasesAndTrimsLegacyCurrencies() throws Exception {
        Flyway.configure().dataSource(URL, "sa", "").target("1").load().migrate();

        try (Connection connection = DriverManager.getConnection(URL, "sa", "");
             Statement statement = connection.createStatement()) {
            statement.executeUpdate("""
                    INSERT INTO transactions (type, amount, currency, date, concept, created_at, updated_at)
                    VALUES ('INCOME', 1.00, 'eur', DATE '2026-06-01', 'A', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP),
                           ('INCOME', 1.00, 'Usd', DATE '2026-06-02', 'B', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP),
                           ('INCOME', 1.00, ' gb', DATE '2026-06-03', 'C', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                    """);

            // Up to V4 only: the tenant-ownership migration (V5) needs an owner, which this V2 test has none of.
            Flyway.configure().dataSource(URL, "sa", "").target("4").load().migrate();

            List<String> currencies = new ArrayList<>();
            try (ResultSet rs = statement.executeQuery("SELECT currency FROM transactions ORDER BY id")) {
                while (rs.next()) {
                    currencies.add(rs.getString(1));
                }
            }
            assertThat(currencies).containsExactly("EUR", "USD", "GB");
        }
    }
}
