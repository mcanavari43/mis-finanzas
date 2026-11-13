package com.misfinanzas.expensetracker.config;

import com.misfinanzas.expensetracker.domain.UserRole;
import com.misfinanzas.expensetracker.security.PasswordPolicy;
import com.misfinanzas.expensetracker.service.RegistrationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.sql.ResultSet;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;

/**
 * Creates the first account, using plain JDBC so it can run right after the
 * migrations, before JPA is up.
 *
 * The admin named by {@code APP_ADMIN_EMAIL} / {@code APP_ADMIN_PASSWORD} is created, and only while the users
 * table is empty. Without both variables nothing is created and a warning is logged; startup is not blocked by
 * their absence, except under the prod profile ({@code requireAdmin}), where it fails fast. A variable that is
 * set but invalid (malformed email, password breaking the policy) fails startup without echoing the password.
 */
public class UserBootstrap {

    private static final Logger log = LoggerFactory.getLogger(UserBootstrap.class);
    private static final String INSERT =
            "INSERT INTO users (email, password_hash, role, enabled, created_at) VALUES (?, ?, ?, TRUE, ?)";
    /** The address the operator chose is vouched for (issue #183). */
    private static final String VERIFY = "UPDATE users SET email_verified_at = created_at WHERE email = ?";

    private final String adminEmail;
    private final String adminPassword;
    private final boolean requireAdmin;
    private final PasswordEncoder encoder;
    private final Clock clock;
    private final PasswordPolicy policy = PasswordPolicy.bundled();

    /**
     * @param requireAdmin when true (the prod profile), an empty users table without a complete
     *                     APP_ADMIN_EMAIL / APP_ADMIN_PASSWORD stops startup instead of warning: a production
     *                     instance nobody can sign in to is a misconfiguration, not a state to run in
     */
    public UserBootstrap(String adminEmail, String adminPassword, boolean requireAdmin, PasswordEncoder encoder,
                         Clock clock) {
        this.requireAdmin = requireAdmin;
        this.adminEmail = adminEmail == null ? "" : adminEmail.strip().toLowerCase(Locale.ROOT);
        this.adminPassword = adminPassword == null ? "" : adminPassword;
        this.encoder = encoder;
        this.clock = clock;
    }

    public void createInitialUsersIfEmpty(JdbcTemplate jdbc) {
        Integer existing = jdbc.queryForObject("SELECT COUNT(*) FROM users", Integer.class);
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
     * Rows without an enabled admin to own them stop startup here, with the schema untouched (H2 DDL is not
     * transactional, so letting the migration fail halfway would leave it half-applied).
     */
    public void prepareForTenantOwnership(JdbcTemplate jdbc) {
        if (!hasFinancialRows(jdbc)) {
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
        log.info("Created the first admin account from APP_ADMIN_EMAIL");
    }

    private void insert(JdbcTemplate jdbc, String email, String password, UserRole role) {
        jdbc.update(INSERT, email, encoder.encode(password), role.name(), OffsetDateTime.now(clock));
        // The bootstrap may run on a schema staged before V19 (see OwnerBootstrapMigrationStrategy), whose
        // backfill then verifies this account; on a fully migrated schema it is verified here.
        if (hasEmailVerifiedColumn(jdbc)) {
            jdbc.update(VERIFY, email);
        }
    }

    private static boolean hasEmailVerifiedColumn(JdbcTemplate jdbc) {
        Boolean present = jdbc.execute((ConnectionCallback<Boolean>) connection -> {
            try (ResultSet columns = connection.getMetaData().getColumns(null, null, "users", "email_verified_at")) {
                return columns.next();
            }
        });
        return Boolean.TRUE.equals(present);
    }
}
