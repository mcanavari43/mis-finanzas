package com.misfinanzas.expensetracker.repository;

import com.misfinanzas.expensetracker.domain.AiProvider;
import com.misfinanzas.expensetracker.domain.UserAiSettings;
import com.misfinanzas.expensetracker.support.Owners;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/** V6 user_ai_settings through JPA on H2 in PostgreSQL mode (the PostgreSQL twin is in PortableSchemaPostgresIT). */
@SpringBootTest
@Transactional
class UserAiSettingsRepositoryTest {

    private static final Instant NOW = Instant.parse("2026-10-09T10:00:00Z");

    @Autowired
    private UserAiSettingsRepository settings;

    @Autowired
    private UserRepository users;

    @Autowired
    private JdbcTemplate jdbc;

    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager entityManager;

    @Test
    void savedSettingsRoundTripWithTheProviderAsAString() {
        long ana = Owners.create(users, "ana@example.com");

        settings.save(new UserAiSettings(ana, AiProvider.GEMINI, "v1:ciphertext", "wxyz", NOW));
        entityManager.flush();
        entityManager.clear();

        UserAiSettings loaded = settings.findByUserId(ana).orElseThrow();
        assertThat(loaded.getUserId()).isEqualTo(ana);
        assertThat(loaded.getProvider()).isEqualTo(AiProvider.GEMINI);
        assertThat(loaded.getApiKeyCiphertext()).isEqualTo("v1:ciphertext");
        assertThat(loaded.getKeyHint()).isEqualTo("wxyz");
        assertThat(loaded.getUpdatedAt()).isEqualTo(NOW);
        assertThat(jdbc.queryForObject("SELECT provider FROM user_ai_settings WHERE user_id = ?", String.class, ana))
                .isEqualTo("GEMINI");
    }

    @Test
    void settingsAreScopedToTheirUser() {
        long ana = Owners.create(users, "ana@example.com");
        long ben = Owners.create(users, "ben@example.com");
        settings.save(new UserAiSettings(ana, AiProvider.OPENROUTER, "v1:ana", "aaaa", NOW));

        assertThat(settings.findByUserId(ben)).isEmpty();
        assertThat(settings.findByUserId(ana)).isPresent();
    }

    @Test
    void savingAgainReplacesTheRowOfThatUserOnly() {
        long ana = Owners.create(users, "ana@example.com");
        long ben = Owners.create(users, "ben@example.com");
        settings.save(new UserAiSettings(ana, AiProvider.OPENROUTER, "v1:ana-1", "1111", NOW));
        settings.save(new UserAiSettings(ben, AiProvider.GEMINI, "v1:ben", "bbbb", NOW));
        entityManager.flush();
        entityManager.clear();

        UserAiSettings existing = settings.findByUserId(ana).orElseThrow();
        existing.replace(AiProvider.GEMINI, "v1:ana-2", "2222", NOW.plusSeconds(60));
        settings.save(existing);
        entityManager.flush();
        entityManager.clear();

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM user_ai_settings", Integer.class)).isEqualTo(2);
        UserAiSettings updated = settings.findByUserId(ana).orElseThrow();
        assertThat(updated.getProvider()).isEqualTo(AiProvider.GEMINI);
        assertThat(updated.getApiKeyCiphertext()).isEqualTo("v1:ana-2");
        assertThat(updated.getKeyHint()).isEqualTo("2222");
        assertThat(settings.findByUserId(ben).orElseThrow().getApiKeyCiphertext()).isEqualTo("v1:ben");
    }

    @Test
    void deleteRemovesOnlyTheCallersRow() {
        long ana = Owners.create(users, "ana@example.com");
        long ben = Owners.create(users, "ben@example.com");
        settings.save(new UserAiSettings(ana, AiProvider.OPENROUTER, "v1:ana", "aaaa", NOW));
        settings.save(new UserAiSettings(ben, AiProvider.OPENROUTER, "v1:ben", "bbbb", NOW));
        entityManager.flush();

        assertThat(settings.deleteByUserId(ana)).isEqualTo(1);
        assertThat(settings.deleteByUserId(ana)).isZero();

        entityManager.clear();
        assertThat(settings.findByUserId(ana)).isEmpty();
        assertThat(settings.findByUserId(ben)).isPresent();
    }

    @Test
    void toStringNeverContainsTheCiphertextOrTheHint() {
        UserAiSettings row = new UserAiSettings(7L, AiProvider.GEMINI, "v1:SECRET-CIPHERTEXT", "wxyz", NOW);

        assertThat(row.toString()).doesNotContain("SECRET-CIPHERTEXT").doesNotContain("wxyz");
    }
}
