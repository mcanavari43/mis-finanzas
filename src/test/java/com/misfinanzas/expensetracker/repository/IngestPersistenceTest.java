package com.misfinanzas.expensetracker.repository;

import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.domain.IngestToken;
import com.misfinanzas.expensetracker.domain.Transaction;
import com.misfinanzas.expensetracker.domain.TransactionSource;
import com.misfinanzas.expensetracker.domain.TransactionType;
import com.misfinanzas.expensetracker.support.Owners;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

/** V18 ingest_token and the ingest columns of transaction, through JPA (repositories arrive in 1b). */
@DataJpaTest
class IngestPersistenceTest {

    private static final Instant CREATED = Instant.parse("2026-10-10T10:00:00Z");
    private static final String HASH = "a".repeat(64);

    @Autowired
    private TestEntityManager em;

    @Autowired
    private UserRepository users;

    @Autowired
    private JdbcTemplate jdbc;

    private long userId;

    @BeforeEach
    void createOwner() {
        userId = Owners.create(users, "a@example.com");
    }

    @Test
    void anIngestTransactionRoundTripsItsSourceReviewFlagKeyMerchantAndCreatedAt() {
        Category category = em.persist(new Category(userId, "Supermercado", "supermercado"));
        Transaction saved = em.persistAndFlush(Transaction.ingested(userId, new BigDecimal("12.50"), "EUR",
                LocalDate.of(2026, 10, 9), "Mercadona", category, "key-1", "mercadona", CREATED));
        long id = saved.getId();
        em.clear();

        Transaction loaded = em.find(Transaction.class, id);
        assertThat(loaded.getType()).isEqualTo(TransactionType.EXPENSE);
        assertThat(loaded.getSource()).isEqualTo(TransactionSource.INGEST);
        assertThat(loaded.isNeedsReview()).isTrue();
        assertThat(loaded.getIngestKey()).isEqualTo("key-1");
        assertThat(loaded.getIngestMerchant()).isEqualTo("mercadona");
        assertThat(loaded.getCreatedAt()).isEqualTo(CREATED);
        assertThat(jdbc.queryForObject("SELECT source FROM transactions WHERE id = ?", String.class, id))
                .isEqualTo("INGEST");
    }

    @Test
    void anIngestTokenRoundTripsWithANullLastUsedAt() {
        IngestToken saved = em.persistAndFlush(new IngestToken(userId, HASH, "My phone", "es", "Europe/Madrid", CREATED));
        long id = saved.getId();
        em.clear();

        IngestToken loaded = em.find(IngestToken.class, id);
        assertThat(loaded.getUserId()).isEqualTo(userId);
        assertThat(loaded.getTokenHash()).isEqualTo(HASH);
        assertThat(loaded.getLabel()).isEqualTo("My phone");
        assertThat(loaded.getLang()).isEqualTo("es");
        assertThat(loaded.getZoneId()).isEqualTo("Europe/Madrid");
        assertThat(loaded.getCreatedAt()).isEqualTo(CREATED);
        assertThat(loaded.getLastUsedAt()).isNull();
        assertThat(loaded.getRevokedAt()).isNull();
        assertThat(loaded.isActive()).isTrue();
    }
}
