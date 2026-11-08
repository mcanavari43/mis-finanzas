package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.domain.IngestToken;
import com.misfinanzas.expensetracker.repository.IngestTokenRepository;
import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.support.Owners;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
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

/**
 * The five-token cap holds under simultaneous creations, because they serialise on the owner's row lock. Not
 * {@code @Transactional}: each racer needs its own committed transaction. The PostgreSQL twin is
 * {@code IngestTokenConcurrencyPostgresIT}.
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:IngestTokenConcurrency;MODE=PostgreSQL;"
        + "DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1")
class IngestTokenConcurrencyTest {

    private static final ZoneId ROME = ZoneId.of("Europe/Rome");

    @Autowired
    private IngestTokenService service;

    @Autowired
    private IngestTokenRepository tokens;

    @Autowired
    private UserRepository users;

    @Autowired
    private JdbcTemplate jdbc;

    @AfterEach
    void cleanUp() {
        jdbc.update("DELETE FROM ingest_token");
        jdbc.update("DELETE FROM users");
    }

    private void createTokens(long owner, int count) {
        for (int i = 0; i < count; i++) {
            service.create(owner, "token " + i, Locale.forLanguageTag("es"), ROME);
        }
    }

    @Test
    void simultaneousCreationsAtFourActiveTokensLeaveExactlyFive() throws Exception {
        int racers = 8;
        int rounds = 5;
        ExecutorService pool = Executors.newFixedThreadPool(racers);
        try {
            for (int round = 0; round < rounds; round++) {
                long owner = Owners.create(users, "race" + round + "@example.com");
                createTokens(owner, 4);
                CyclicBarrier barrier = new CyclicBarrier(racers);
                List<Future<Boolean>> results = new ArrayList<>();
                for (int i = 0; i < racers; i++) {
                    int n = i;
                    results.add(pool.submit(() -> {
                        barrier.await(30, TimeUnit.SECONDS);
                        try {
                            service.create(owner, "racer " + n, Locale.forLanguageTag("es"), ROME);
                            return true;
                        } catch (IngestTokenRejectedException e) {
                            return false;
                        }
                    }));
                }
                int succeeded = 0;
                for (Future<Boolean> result : results) {
                    if (result.get(30, TimeUnit.SECONDS)) {
                        succeeded++;
                    }
                }
                assertThat(succeeded).as("round %d successes", round).isEqualTo(1);
                assertThat(tokens.countByUserIdAndRevokedAtIsNull(owner)).as("round %d active", round).isEqualTo(5);
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void aRevokedTokenFreesASlotForTheNextCreation() {
        long owner = Owners.create(users, "revoke-then-create@example.com");
        createTokens(owner, 5);
        IngestToken first = service.all(owner).get(0);

        service.revoke(owner, first.getId());
        service.create(owner, "replacement", Locale.forLanguageTag("es"), ROME);

        assertThat(tokens.countByUserIdAndRevokedAtIsNull(owner)).isEqualTo(5);
        assertThat(service.all(owner)).hasSize(6);
    }
}
