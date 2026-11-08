package com.misfinanzas.expensetracker.support;

import com.misfinanzas.expensetracker.repository.TransactionRepository;
import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.service.ExpenseIngestService;
import com.misfinanzas.expensetracker.service.AmountParser;
import com.misfinanzas.expensetracker.service.IngestExpense;
import com.misfinanzas.expensetracker.service.IngestIdentity;
import com.misfinanzas.expensetracker.service.IngestResult;
import com.misfinanzas.expensetracker.service.IngestTokenRevokedException;
import com.misfinanzas.expensetracker.service.IngestTokenService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Simultaneous ingest requests against a real database (spec R12, R16): they must leave exactly one row, because
 * they serialise on the owner's {@code users} row lock. The scenarios are shared by the H2 test in the default
 * suite and the PostgreSQL one. Not transactional: every racer commits on its own, so the rows are removed
 * explicitly.
 */
public abstract class ExpenseIngestRaces {

    private static final Locale ES = Locale.forLanguageTag("es");
    private static final ZoneId ROME = ZoneId.of("Europe/Rome");
    private static final int RACERS = 8;
    private static final int ROUNDS = 10;

    @Autowired
    private ExpenseIngestService ingest;

    @Autowired
    private IngestTokenService tokens;

    @Autowired
    private TransactionRepository transactions;

    @Autowired
    private UserRepository users;

    @Autowired
    private JdbcTemplate jdbc;

    @AfterEach
    void removeEverythingTheRacersCommitted() {
        jdbc.update("DELETE FROM transactions");
        jdbc.update("DELETE FROM categories");
        jdbc.update("DELETE FROM ingest_token");
        jdbc.update("DELETE FROM users");
    }

    private IngestIdentity newToken(long owner, String label) {
        return new IngestIdentity(owner, tokens.create(owner, label, ES, ROME).id(), ES, ROME);
    }

    private static IngestExpense expense(String amount, String merchant, String key) {
        return new IngestExpense(AmountParser.parseText(amount), "EUR", merchant, null, null, key);
    }

    /** Fires one request per racer at the same instant; racer i uses {@code identities[i % n]} and {@code expenses[i % m]}. */
    private List<IngestResult> race(List<IngestIdentity> identities, List<IngestExpense> expenses) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(RACERS);
        try {
            CyclicBarrier barrier = new CyclicBarrier(RACERS);
            List<Future<IngestResult>> futures = new ArrayList<>();
            for (int i = 0; i < RACERS; i++) {
                IngestIdentity who = identities.get(i % identities.size());
                IngestExpense expense = expenses.get(i % expenses.size());
                futures.add(pool.submit(() -> {
                    barrier.await(30, TimeUnit.SECONDS);
                    return ingest.ingest(who, expense);
                }));
            }
            List<IngestResult> results = new ArrayList<>();
            for (Future<IngestResult> future : futures) {
                results.add(future.get(60, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }

    private int rowsOf(long owner) {
        return Owners.transactionsOf(transactions, owner).size();
    }

    @Test
    void identicalKeylessRequestsThroughTwoTokensOfOneUserCreateOneRow() throws Exception {
        // The first request of a JVM is slow and would let the rest queue up behind it, so it is a warm-up.
        long warmUp = Owners.create(users, "warm-up@example.com");
        race(List.of(newToken(warmUp, "phone")), List.of(expense("1,00", "Warm up", null)));

        for (int round = 0; round < ROUNDS; round++) {
            long owner = Owners.create(users, "keyless" + round + "@example.com");

            List<IngestResult> results = race(List.of(newToken(owner, "phone"), newToken(owner, "tablet")),
                    List.of(expense("12,50", "Mercadona", null)));

            assertThat(results).as("round %d created", round).filteredOn(IngestResult::created).hasSize(1);
            assertThat(results).extracting(IngestResult::id).containsOnly(results.get(0).id());
            assertThat(rowsOf(owner)).as("round %d rows", round).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM categories WHERE user_id = ?", Integer.class, owner))
                    .as("round %d uncategorized categories", round).isEqualTo(1);
        }
    }

    @Test
    void theSameIdempotencyKeyCreatesOneRowWhateverTheContent() throws Exception {
        long owner = Owners.create(users, "keyed@example.com");

        List<IngestResult> results = race(List.of(newToken(owner, "phone"), newToken(owner, "tablet")),
                List.of(expense("12,50", "Mercadona", "same-key"), expense("99,99", "Other", "same-key")));

        assertThat(results).filteredOn(IngestResult::created).hasSize(1);
        assertThat(results).extracting(IngestResult::id).containsOnly(results.get(0).id());
        assertThat(rowsOf(owner)).isEqualTo(1);
    }

    @Test
    void theSameRequestFromTwoUsersCreatesOneRowForEach() throws Exception {
        long first = Owners.create(users, "first@example.com");
        long second = Owners.create(users, "second@example.com");

        List<IngestResult> results = race(List.of(newToken(first, "one"), newToken(second, "two")),
                List.of(expense("12,50", "Mercadona", "shared-key")));

        assertThat(results).filteredOn(IngestResult::created).hasSize(2);
        assertThat(rowsOf(first)).isEqualTo(1);
        assertThat(rowsOf(second)).isEqualTo(1);
    }

    @Test
    void aTokenRevokedBeforeTheRequestWritesNothing() {
        long owner = Owners.create(users, "revoked@example.com");
        IngestIdentity revoked = newToken(owner, "lost phone");
        tokens.revoke(owner, revoked.tokenId());

        assertThatThrownBy(() -> ingest.ingest(revoked, expense("12,50", "Mercadona", null)))
                .isInstanceOf(IngestTokenRevokedException.class);

        assertThat(rowsOf(owner)).isZero();
    }
}
