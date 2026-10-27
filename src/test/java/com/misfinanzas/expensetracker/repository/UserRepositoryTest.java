package com.misfinanzas.expensetracker.repository;

import com.misfinanzas.expensetracker.domain.User;
import com.misfinanzas.expensetracker.domain.UserRole;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * V4 users table through JPA on H2 in PostgreSQL mode (the real-PostgreSQL
 * twin lives in {@code UsersSchemaPostgresIT}).
 */
@SpringBootTest
@Transactional
class UserRepositoryTest {

    private static final Instant NOW = Instant.parse("2026-10-08T10:00:00Z");

    @Autowired
    private UserRepository users;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void savedUserRoundTripsWithRoleAndDefaults() {
        User saved = users.saveAndFlush(new User("ana@example.com", "$2a$hash", UserRole.ADMIN, NOW));

        User loaded = users.findByEmail("ana@example.com").orElseThrow();

        assertThat(loaded.getId()).isEqualTo(saved.getId()).isNotNull();
        assertThat(loaded.getRole()).isEqualTo(UserRole.ADMIN);
        assertThat(loaded.isEnabled()).isTrue();
        assertThat(loaded.getCreatedAt()).isEqualTo(NOW);
        assertThat(loaded.getLastLoginAt()).isNull();
        assertThat(jdbc.queryForObject("SELECT role FROM users WHERE id = ?", String.class, saved.getId()))
                .isEqualTo("ADMIN");
    }

    @Test
    void findByEmailMissesUnknownEmail() {
        users.saveAndFlush(new User("ana@example.com", "$2a$hash", UserRole.USER, NOW));

        assertThat(users.findByEmail("other@example.com")).isEmpty();
    }

    @Test
    void duplicateEmailIsRejectedByTheUniqueConstraint() {
        users.saveAndFlush(new User("ana@example.com", "$2a$hash", UserRole.USER, NOW));

        assertThatThrownBy(() -> users.saveAndFlush(new User("ana@example.com", "$2a$other", UserRole.USER, NOW)))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("uk_users_email");
    }

    @Test
    void unknownRoleIsRejectedByTheCheckConstraint() {
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO users (email, password_hash, role, enabled, created_at)
                VALUES ('x@example.com', 'h', 'ROOT', TRUE, CURRENT_TIMESTAMP)
                """))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_users_role");
    }

    @Test
    void persistentLoginsTableExistsForRememberMe() {
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM persistent_logins", Integer.class)).isZero();
    }

    @Test
    void defaultCurrencyStartsAutomatic_andIsStoredAndClearedForThatUserOnly() {
        long ana = users.saveAndFlush(new User("ana@example.com", "$2a$hash", UserRole.USER, NOW)).getId();
        long bob = users.saveAndFlush(new User("bob@example.com", "$2a$hash", UserRole.USER, NOW)).getId();
        assertThat(users.findDefaultCurrencyById(ana)).isEmpty();

        assertThat(users.updateDefaultCurrency(ana, "ARS")).isEqualTo(1);

        assertThat(users.findDefaultCurrencyById(ana)).contains("ARS");
        assertThat(users.findById(ana).orElseThrow().getDefaultCurrency()).isEqualTo("ARS");
        assertThat(users.findDefaultCurrencyById(bob)).isEmpty();

        users.updateDefaultCurrency(ana, null);

        assertThat(users.findDefaultCurrencyById(ana)).isEmpty();
        assertThat(jdbc.queryForObject("select default_currency from users where id = ?", String.class, ana)).isNull();
    }

    @Test
    void toneDefaultsToNormal_andIsUpdatedForThatUserOnly() {
        long ana = users.saveAndFlush(new User("ana@example.com", "$2a$hash", UserRole.USER, NOW)).getId();
        long bob = users.saveAndFlush(new User("bob@example.com", "$2a$hash", UserRole.USER, NOW)).getId();
        assertThat(users.findToneById(ana)).contains("normal");

        assertThat(users.updateTone(ana, "angry")).isEqualTo(1);

        assertThat(users.findToneById(ana)).contains("angry");
        assertThat(users.findToneById(bob)).contains("normal");
        assertThat(users.findToneById(987_654L)).isEmpty();
    }

    @Test
    void aUserLoadedEarlierDoesNotKeepAStaleToneAfterTheUpdate() {
        long ana = users.saveAndFlush(new User("ana@example.com", "$2a$hash", UserRole.USER, NOW)).getId();
        User managed = users.findById(ana).orElseThrow();
        assertThat(managed.getTone()).isEqualTo("normal");

        users.updateTone(ana, "angry");

        assertThat(users.findById(ana).orElseThrow().getTone()).isEqualTo("angry");
    }

    @Test
    void anUnknownToneIsRejectedByTheCheckConstraint() {
        long ana = users.saveAndFlush(new User("ana@example.com", "$2a$hash", UserRole.USER, NOW)).getId();

        assertThatThrownBy(() -> users.updateTone(ana, "furious"))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_users_tone");
    }
}
