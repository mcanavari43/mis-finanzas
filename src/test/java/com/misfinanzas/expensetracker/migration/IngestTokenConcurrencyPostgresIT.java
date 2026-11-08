package com.misfinanzas.expensetracker.migration;

import com.misfinanzas.expensetracker.repository.IngestTokenRepository;
import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.service.IngestTokenRejectedException;
import com.misfinanzas.expensetracker.service.IngestTokenService;
import com.misfinanzas.expensetracker.support.Owners;
import com.misfinanzas.expensetracker.support.PostgresContainerConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The five-token cap under simultaneous creations on a real PostgreSQL, where {@code SELECT ... FOR UPDATE} on the
 * owner's row is what serialises them. Skipped when Docker is not available. Not {@code @Transactional}: every
 * racer commits on its own, so the rows are removed explicitly.
 */
@Tag("postgres")
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@Import(PostgresContainerConfig.class)
class IngestTokenConcurrencyPostgresIT {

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

    @Test
    void manySimultaneousCreationsAtFourActiveTokensLeaveExactlyFive() throws Exception {
        long owner = Owners.create(users, "race@example.com");
        for (int i = 0; i < 4; i++) {
            service.create(owner, "token " + i, Locale.forLanguageTag("es"), ROME);
        }
        int racers = 4;
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(racers);
        try {
            List<Future<Boolean>> results = new ArrayList<>();
            for (int i = 0; i < racers; i++) {
                int n = i;
                results.add(pool.submit(() -> {
                    start.await();
                    try {
                        service.create(owner, "racer " + n, Locale.forLanguageTag("es"), ROME);
                        return true;
                    } catch (IngestTokenRejectedException e) {
                        return false;
                    }
                }));
            }
            start.countDown();
            int succeeded = 0;
            for (Future<Boolean> result : results) {
                if (result.get(30, TimeUnit.SECONDS)) {
                    succeeded++;
                }
            }
            assertThat(succeeded).isEqualTo(1);
            assertThat(tokens.countByUserIdAndRevokedAtIsNull(owner)).isEqualTo(5);
        } finally {
            pool.shutdownNow();
        }
    }
}
