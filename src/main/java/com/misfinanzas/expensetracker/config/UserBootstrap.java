package com.misfinanzas.expensetracker.config;

import com.misfinanzas.expensetracker.domain.UserRole;
import com.misfinanzas.expensetracker.security.PasswordPolicy;
import com.misfinanzas.expensetracker.service.DefaultCategories;
import com.misfinanzas.expensetracker.service.RegistrationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.List;
import java.util.Locale;

/**
 * Creates the first account, using plain JDBC so it can run right after the
 * migrations, before JPA is up.
 *
 * <ul>
 *   <li>Normal profiles: the admin named by {@code APP_ADMIN_EMAIL} /
 *       {@code APP_ADMIN_PASSWORD}, and only while the users table is empty.
 *       Without both variables nothing is created and a warning is logged;
 *       startup is not blocked by their absence, except under the prod profile
 *       ({@code requireAdmin}), where it fails fast. A variable that is set but
 *       invalid (malformed email, password breaking the policy) fails startup
 *       without echoing the password.</li>
 *   <li>Demo profile: the demo user (nobody can log in as it: its password is
 *       random and discarded), created once.</li>
 * </ul>
 */
public class UserBootstrap {

    /** Login name of the account the demo profile signs every visitor in as. */
    public static final String DEMO_EMAIL = "demo@demo.invalid";

    private static final Logger log = LoggerFactory.getLogger(UserBootstrap.class);
    private static final String INSERT =
            "INSERT INTO users (email, password_hash, role, enabled, created_at) VALUES (?, ?, ?, TRUE, ?)";

    private final String adminEmail;
    private final String adminPassword;
    private final boolean demo;
    private final boolean requireAdmin;
    private final PasswordEncoder encoder;
    private final Clock clock;
    private final PasswordPolicy policy = PasswordPolicy.bundled();
    private static final String INSERT_CATEGORY =
            "INSERT INTO categories (user_id, display_name, normalized_key, color_slot) VALUES (?, ?, ?, ?)";

    /** Set when this run created the first admin, who still needs the default categories. */
    private boolean adminCreated;

    public UserBootstrap(String adminEmail, String adminPassword, boolean demo, PasswordEncoder encoder, Clock clock) {
        this(adminEmail, adminPassword, demo, false, encoder, clock);
    }

    /**
     * @param requireAdmin when true (the prod profile), an empty users table without a complete
     *                     APP_ADMIN_EMAIL / APP_ADMIN_PASSWORD stops startup instead of warning: a production
     *                     instance nobody can sign in to is a misconfiguration, not a state to run in
     */
    public UserBootstrap(String adminEmail, String adminPassword, boolean demo, boolean requireAdmin,
                         PasswordEncoder encoder, Clock clock) {
        this.requireAdmin = requireAdmin;
        this.adminEmail = adminEmail == null ? "" : adminEmail.strip().toLowerCase(Locale.ROOT);
        this.adminPassword = adminPassword == null ? "" : adminPassword;
        this.demo = demo;
        this.encoder = encoder;
        this.clock = clock;
    }

    public void createInitialUsersIfEmpty(JdbcTemplate jdbc) {
        if (demo) {
            createDemoUserIfMissing(jdbc);
            return;
        }
        // The demo row does not count: a database that only holds it still needs its admin.
        Integer existing = jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE email <> ?", Integer.class,
                DEMO_EMAIL);
        if (existing != null && existing > 0) {
            if (!adminEmail.isEmpty() || !adminPassword.isEmpty()) {
                log.warn("APP_ADMIN_EMAIL / APP_ADMIN_PASSWORD are set but accounts already exist: they are ignored.");
            }
            return;
        }
        if (requireAdmin && (adminEmail.isEmpty() || adminPassword.isEmpty())) {
            throw new IllegalStateException("No accounts exist and APP_ADMIN_EMAIL / APP_ADMIN_PASSWORD are not both"
                    + " set, so nobody could ever sign in. Set both (a valid email and a password that meets the"
                    + " policy) and restart; see deploy/README.md section 13.2.");
        }
        if (adminEmail.isEmpty() && adminPassword.isEmpty()) {
            log.warn("No users exist and APP_ADMIN_EMAIL / APP_ADMIN_PASSWORD are not set: nobody can log in."
                    + " Set both and restart to create the first admin.");
            return;
        }
        if (adminEmail.isEmpty() || adminPassword.isEmpty()) {
            log.warn("No users exist and only one of APP_ADMIN_EMAIL / APP_ADMIN_PASSWORD is set: no admin created.");
            return;
        }
        createAdmin(jdbc);
    }

    /**
     * Runs after the staged migration to V4 and before the tenant-ownership
     * migration, which gives every existing financial row to the lowest-id enabled admin.
     *
     * <ul>
     *   <li>Normal profiles: rows without an enabled admin to own them stop startup
     *       here, with the schema untouched (H2 DDL is not transactional, so
     *       letting the migration fail halfway would leave it half-applied).
     *       The demo row never counts as an owner.</li>
     *   <li>Demo profile: its rows are fictitious and reseeded at startup, so
     *       they are discarded instead of being handed to the demo user.</li>
     * </ul>
     */
    public void prepareForTenantOwnership(JdbcTemplate jdbc) {
        if (!hasFinancialRows(jdbc)) {
            return;
        }
        if (demo) {
            // Data-based guard: the profile flag alone must never be enough to wipe a real database.
            Integer realAccounts = jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE email <> ?", Integer.class,
                    DEMO_EMAIL);
            if (realAccounts != null && realAccounts > 0) {
                throw new IllegalStateException("The demo profile is active but this database holds a real account"
                        + " and financial data. Refusing to discard anything: check SPRING_PROFILES_ACTIVE."
                        + " Nothing was migrated.");
            }
            jdbc.update("DELETE FROM category_budgets");
            jdbc.update("DELETE FROM transactions");
            jdbc.update("DELETE FROM categories");
            log.info("Discarded the previous demo data: it is reseeded for the demo user");
            return;
        }
        List<String> owners = jdbc.queryForList(
                "SELECT email FROM users WHERE role = ? AND enabled = TRUE ORDER BY id", String.class,
                UserRole.ADMIN.name());
        if (owners.isEmpty()) {
            throw new IllegalStateException("The database holds financial data but no enabled admin account to own"
                    + " it. Set APP_ADMIN_EMAIL and APP_ADMIN_PASSWORD (a valid email and a password that meets the"
                    + " policy) and restart; see deploy/README.md section 13.2. Nothing was migrated.");
        }
        log.info("Existing financial data will be owned by the lowest-id enabled admin: {}", owners.get(0));
    }

    private static boolean hasFinancialRows(JdbcTemplate jdbc) {
        for (String table : List.of("categories", "transactions", "category_budgets")) {
            Integer rows = jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
            if (rows != null && rows > 0) {
                return true;
            }
        }
        return false;
    }

    private void createAdmin(JdbcTemplate jdbc) {
        if (!RegistrationService.isPlausibleEmail(adminEmail)) {
            throw new IllegalStateException("APP_ADMIN_EMAIL is not a valid email address (got '" + adminEmail
                    + "'): it must look like name@example.com, the form the sign-in page accepts. Fix it in"
                    + " deploy/prod/.env and restart; see deploy/README.md section 13.2.");
        }
        List<PasswordPolicy.Violation> violations = policy.check(adminPassword, adminEmail);
        if (!violations.isEmpty()) {
            throw new IllegalStateException("APP_ADMIN_PASSWORD does not meet the password policy: " + violations);
        }
        insert(jdbc, adminEmail, adminPassword, UserRole.ADMIN);
        adminCreated = true;
        log.info("Created the first admin account from APP_ADMIN_EMAIL");
    }

    /**
     * Gives the admin created by this run the default categories, in Spanish (no language is known at
     * bootstrap). Runs once the schema is fully migrated, because categories only have an owner from V5 on.
     * An admin who adopted legacy data already has categories and is left as it is; so is every account
     * that existed before this run, and the demo user (the demo seeder brings its own data).
     */
    public void seedDefaultCategoriesForNewAdmin(JdbcTemplate jdbc) {
        if (!adminCreated) {
            return;
        }
        adminCreated = false;
        Long adminId = jdbc.queryForObject("SELECT id FROM users WHERE email = ?", Long.class, adminEmail);
        Integer owned = jdbc.queryForObject("SELECT COUNT(*) FROM categories WHERE user_id = ?", Integer.class,
                adminId);
        if (owned != null && owned > 0) {
            return;
        }
        for (DefaultCategories.Seed seed : DefaultCategories.seedsFor(DefaultCategories.DEFAULT_LOCALE)) {
            jdbc.update(INSERT_CATEGORY, adminId, seed.displayName(), seed.normalizedKey(), seed.colorSlot());
        }
        log.info("Gave the first admin the default categories");
    }

    private void createDemoUserIfMissing(JdbcTemplate jdbc) {
        Integer present = jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE email = ?", Integer.class, DEMO_EMAIL);
        if (present != null && present > 0) {
            return;
        }
        byte[] random = new byte[32];
        new SecureRandom().nextBytes(random);
        insert(jdbc, DEMO_EMAIL, Base64.getUrlEncoder().withoutPadding().encodeToString(random), UserRole.USER);
        log.info("Created the demo user");
    }

    private void insert(JdbcTemplate jdbc, String email, String password, UserRole role) {
        jdbc.update(INSERT, email, encoder.encode(password), role.name(), OffsetDateTime.now(clock));
    }
}
