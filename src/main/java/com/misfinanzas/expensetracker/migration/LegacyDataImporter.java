package com.misfinanzas.expensetracker.migration;

import com.misfinanzas.expensetracker.domain.CategoryBudget;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.sql.DataSource;
import java.io.PrintStream;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * One-off tool for the production cutover (docs/runbook-h2-to-postgres.md): copies the interim
 * instance's single-tenant data (categories, transactions, category budgets; the schema of Flyway
 * V1..V3) out of its H2 file into a database that the multi-user application has already migrated,
 * giving every row to the owner account.
 *
 * <p>Guarantees: ids are preserved; everything happens in one target transaction; the target must
 * hold no financial rows yet; the owner must be an existing, enabled admin; counts and per-currency
 * amount sums of source and target are compared before anything is committed; identity sequences are
 * moved above the highest imported id so new rows never collide. The source is opened read-only and
 * is never created if it does not exist. {@code --dry-run} does all of it and rolls back.
 *
 * <p>Run it with the application's own jar (no extra tooling), see the runbook:
 * {@code java -Dloader.main=com.misfinanzas.expensetracker.migration.LegacyDataImporter
 * -cp app.jar org.springframework.boot.loader.launch.PropertiesLauncher --dry-run}. Settings come from
 * environment variables so the password never appears in a process listing.
 */
public final class LegacyDataImporter {

    private static final int BATCH = 500;
    private static final List<String> REQUIRED_ENV =
            List.of("LEGACY_H2_PATH", "TARGET_URL", "TARGET_USER", "TARGET_PASSWORD", "OWNER_EMAIL");

    /** Row counts and amount totals, in a form that is directly comparable between the two databases. */
    record Summary(long categories, Map<String, String> transactionGroups, Map<String, String> budgetGroups,
                   long budgets) {

        long transactions() {
            return countOf(transactionGroups);
        }

        private static long countOf(Map<String, String> groups) {
            return groups.values().stream().mapToLong(v -> Long.parseLong(v.substring(0, v.indexOf(':')))).sum();
        }
    }

    /** What an import did: the verified counts and whether the target transaction was committed. */
    public record Report(long categories, long transactions, long budgets, boolean committed, Summary summary) {
    }

    private final DataSource source;
    private final DataSource target;
    private final String ownerEmail;
    private final boolean dryRun;

    public LegacyDataImporter(DataSource source, DataSource target, String ownerEmail, boolean dryRun) {
        this.source = source;
        this.target = target;
        this.ownerEmail = ownerEmail == null ? "" : ownerEmail.strip().toLowerCase(Locale.ROOT);
        this.dryRun = dryRun;
    }

    public Report run() {
        try (Connection from = source.getConnection(); Connection to = target.getConnection()) {
            from.setReadOnly(true);
            to.setAutoCommit(false);
            try {
                Report report = importAll(from, to);
                if (dryRun) {
                    to.rollback();
                } else {
                    resetSequences(to);
                    to.commit();
                }
                return new Report(report.categories(), report.transactions(), report.budgets(), !dryRun,
                        report.summary());
            } catch (SQLException | RuntimeException e) {
                to.rollback();
                throw e;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("The import failed: " + e.getMessage(), e);
        }
    }

    private Report importAll(Connection from, Connection to) throws SQLException {
        long ownerId = findOwner(to);
        requireEmptyTarget(to);
        Summary expected = summarize(from, null);

        copyCategories(from, to, ownerId);
        copyTransactions(from, to, ownerId);
        copyBudgets(from, to, ownerId);

        Summary actual = summarize(to, ownerId);
        List<String> differences = differences(expected, actual);
        if (!differences.isEmpty()) {
            throw new IllegalStateException("Verification failed, nothing was committed: " + differences);
        }
        return new Report(actual.categories(), actual.transactions(), actual.budgets(), false, actual);
    }

    private long findOwner(Connection to) throws SQLException {
        try (PreparedStatement statement = to.prepareStatement(
                "SELECT id FROM users WHERE email = ? AND role = 'ADMIN' AND enabled = TRUE")) {
            statement.setString(1, ownerEmail);
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) {
                    throw new IllegalStateException("The owner must be an existing, enabled admin account of the new"
                            + " application: start it once with APP_ADMIN_EMAIL / APP_ADMIN_PASSWORD first");
                }
                return rows.getLong(1);
            }
        }
    }

    private static void requireEmptyTarget(Connection to) throws SQLException {
        for (String table : List.of("categories", "transactions", "category_budgets")) {
            if (count(to, "SELECT COUNT(*) FROM " + table) > 0) {
                throw new IllegalStateException("The target table " + table + " is not empty: refusing to import"
                        + " into a database that already holds financial data");
            }
        }
    }

    private static long count(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement(); ResultSet rows = statement.executeQuery(sql)) {
            rows.next();
            return rows.getLong(1);
        }
    }

    private static void copyCategories(Connection from, Connection to, long ownerId) throws SQLException {
        try (Statement read = from.createStatement();
             ResultSet rows = read.executeQuery("SELECT id, display_name, normalized_key FROM categories ORDER BY id");
             PreparedStatement write = to.prepareStatement(
                     "INSERT INTO categories (id, user_id, display_name, normalized_key, color_slot)"
                             + " VALUES (?, ?, ?, ?, ?)")) {
            int pending = 0;
            while (rows.next()) {
                write.setLong(1, rows.getLong("id"));
                write.setLong(2, ownerId);
                write.setString(3, rows.getString("display_name"));
                write.setString(4, rows.getString("normalized_key"));
                // Colours like the V9 backfill: id order, cycling through the twelve slots.
                write.setInt(5, pending % 12 + 1);
                write.addBatch();
                if (++pending % BATCH == 0) {
                    write.executeBatch();
                }
            }
            write.executeBatch();
        }
    }

    private static void copyTransactions(Connection from, Connection to, long ownerId) throws SQLException {
        try (Statement read = from.createStatement();
             ResultSet rows = read.executeQuery("SELECT id, type, amount, currency, date, concept, category_id,"
                     + " created_at, updated_at FROM transactions ORDER BY id");
             PreparedStatement write = to.prepareStatement("INSERT INTO transactions (id, user_id, type, amount,"
                     + " currency, date, concept, category_id, created_at, updated_at)"
                     + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
            int pending = 0;
            while (rows.next()) {
                write.setLong(1, rows.getLong("id"));
                write.setLong(2, ownerId);
                write.setString(3, rows.getString("type"));
                write.setBigDecimal(4, rows.getBigDecimal("amount"));
                write.setString(5, rows.getString("currency"));
                write.setObject(6, rows.getObject("date", java.time.LocalDate.class));
                write.setString(7, rows.getString("concept"));
                long categoryId = rows.getLong("category_id");
                if (rows.wasNull()) {
                    write.setNull(8, Types.BIGINT);
                } else {
                    write.setLong(8, categoryId);
                }
                write.setObject(9, rows.getObject("created_at", OffsetDateTime.class));
                write.setObject(10, rows.getObject("updated_at", OffsetDateTime.class));
                write.addBatch();
                if (++pending % BATCH == 0) {
                    write.executeBatch();
                }
            }
            write.executeBatch();
        }
    }

    private static void copyBudgets(Connection from, Connection to, long ownerId) throws SQLException {
        try (Statement read = from.createStatement();
             ResultSet rows = read.executeQuery(
                     "SELECT id, category_id, currency, monthly_limit FROM category_budgets ORDER BY id");
             PreparedStatement write = to.prepareStatement("INSERT INTO category_budgets (id, user_id, category_id,"
                     + " currency, effective_from, monthly_limit) VALUES (?, ?, ?, ?, ?, ?)")) {
            int pending = 0;
            while (rows.next()) {
                write.setLong(1, rows.getLong("id"));
                write.setLong(2, ownerId);
                write.setLong(3, rows.getLong("category_id"));
                write.setString(4, rows.getString("currency"));
                // The source has one limit per pair and no month: it applies to every month, as it always did.
                write.setObject(5, CategoryBudget.FROM_THE_BEGINNING);
                write.setBigDecimal(6, rows.getBigDecimal("monthly_limit"));
                write.addBatch();
                if (++pending % BATCH == 0) {
                    write.executeBatch();
                }
            }
            write.executeBatch();
        }
    }

    /** Counts and totals; {@code ownerId == null} reads the whole table (the single-tenant source). */
    private static Summary summarize(Connection connection, Long ownerId) throws SQLException {
        String scope = ownerId == null ? "" : " WHERE user_id = " + ownerId;
        Map<String, String> transactions = new TreeMap<>();
        try (Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery("SELECT type, currency, COUNT(*), SUM(amount) FROM transactions"
                     + scope + " GROUP BY type, currency")) {
            while (rows.next()) {
                transactions.put(rows.getString(1) + "/" + rows.getString(2).strip(), format(rows.getLong(3), rows.getBigDecimal(4)));
            }
        }
        Map<String, String> budgets = new TreeMap<>();
        try (Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery("SELECT currency, COUNT(*), COALESCE(SUM(monthly_limit), 0)"
                     + " FROM category_budgets" + scope + " GROUP BY currency")) {
            while (rows.next()) {
                budgets.put(rows.getString(1).strip(), format(rows.getLong(2), rows.getBigDecimal(3)));
            }
        }
        long categories = count(connection, "SELECT COUNT(*) FROM categories" + scope);
        long budgetRows = budgets.values().stream().mapToLong(v -> Long.parseLong(v.substring(0, v.indexOf(':')))).sum();
        return new Summary(categories, transactions, budgets, budgetRows);
    }

    private static String format(long rows, BigDecimal sum) {
        return rows + ":" + sum.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString();
    }

    static List<String> differences(Summary expected, Summary actual) {
        List<String> differences = new ArrayList<>();
        if (expected.categories() != actual.categories()) {
            differences.add("categories: source " + expected.categories() + ", target " + actual.categories());
        }
        compare("transactions", expected.transactionGroups(), actual.transactionGroups(), differences);
        compare("budgets", expected.budgetGroups(), actual.budgetGroups(), differences);
        if (expected.budgets() != actual.budgets()) {
            differences.add("budget rows: source " + expected.budgets() + ", target " + actual.budgets());
        }
        return differences;
    }

    private static void compare(String what, Map<String, String> expected, Map<String, String> actual,
                                List<String> differences) {
        Set<String> keys = new LinkedHashSet<>(expected.keySet());
        keys.addAll(actual.keySet());
        for (String key : keys) {
            String left = expected.get(key);
            String right = actual.get(key);
            if (left == null || !left.equals(right)) {
                differences.add(what + " " + key + " (count:sum): source " + left + ", target " + right);
            }
        }
    }

    /** Moves each identity sequence above the highest imported id so inserts after the import cannot collide. */
    private static void resetSequences(Connection to) throws SQLException {
        boolean postgres = to.getMetaData().getDatabaseProductName().toLowerCase(Locale.ROOT).contains("postgres");
        for (String table : List.of("categories", "transactions", "category_budgets")) {
            long next = count(to, "SELECT COALESCE(MAX(id), 0) + 1 FROM " + table);
            try (Statement statement = to.createStatement()) {
                if (postgres) {
                    statement.execute("SELECT setval(pg_get_serial_sequence('" + table + "', 'id'), " + next
                            + ", false)");
                } else {
                    statement.execute("ALTER TABLE " + table + " ALTER COLUMN id RESTART WITH " + next);
                }
            }
        }
    }

    // ---- command line ----

    public static void main(String[] args) {
        System.exit(run(System.getenv(), args, System.out));
    }

    /** Returns the process exit code: 0 done, 1 failed, 2 wrong usage. */
    static int run(Map<String, String> env, String[] args, PrintStream out) {
        boolean apply = List.of(args).contains("--apply");
        boolean dry = List.of(args).contains("--dry-run");
        if (apply == dry || args.length != 1) {
            out.println("Usage: LegacyDataImporter --dry-run | --apply");
            out.println("Settings come from the environment: " + String.join(", ", REQUIRED_ENV));
            return 2;
        }
        List<String> missing = REQUIRED_ENV.stream().filter(name -> env.get(name) == null).toList();
        if (!missing.isEmpty()) {
            out.println("Missing environment variables: " + String.join(", ", missing));
            return 2;
        }
        String path = env.get("LEGACY_H2_PATH").strip();
        if (path.endsWith(".mv.db")) {
            path = path.substring(0, path.length() - ".mv.db".length());
        }
        // The path goes into an H2 URL, where ';' starts options (INIT=RUNSCRIPT would run arbitrary SQL):
        // only plain path characters are accepted (an optional drive letter keeps Windows paths working).
        if (!path.matches("([A-Za-z]:)?[A-Za-z0-9_./-]+")) {
            out.println("LEGACY_H2_PATH may contain only letters, digits and _ . / - (no ';', quotes or spaces)");
            return 2;
        }
        DriverManagerDataSource legacy = new DriverManagerDataSource(
                "jdbc:h2:file:" + path + ";IFEXISTS=TRUE;ACCESS_MODE_DATA=r", "sa", "");
        DriverManagerDataSource target = new DriverManagerDataSource(
                env.get("TARGET_URL"), env.get("TARGET_USER"), env.get("TARGET_PASSWORD"));
        try {
            Report report = new LegacyDataImporter(legacy, target, env.get("OWNER_EMAIL"), dry).run();
            print(report, out);
            return 0;
        } catch (RuntimeException e) {
            // Never the settings: only what failed.
            out.println("FAILED: " + e.getClass().getSimpleName() + ": " + e.getMessage());
            return 1;
        }
    }

    private static void print(Report report, PrintStream out) {
        out.println("categories: " + report.categories());
        out.println("transactions: " + report.transactions());
        out.println("budgets: " + report.budgets());
        report.summary().transactionGroups().forEach((key, value) -> out.println("  transactions " + key
                + ": " + value.replace(":", " rows, sum ")));
        report.summary().budgetGroups().forEach((key, value) -> out.println("  budgets " + key
                + ": " + value.replace(":", " rows, sum ")));
        out.println("VERIFIED: source and target counts and sums match");
        out.println(report.committed()
                ? "COMMITTED: the data now belongs to the owner and the id sequences were moved above the imported ids"
                : "DRY RUN: nothing was written to the target.");
    }
}
