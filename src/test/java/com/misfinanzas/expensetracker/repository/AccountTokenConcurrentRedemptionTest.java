package com.misfinanzas.expensetracker.repository;

import com.misfinanzas.expensetracker.domain.AccountToken;
import com.misfinanzas.expensetracker.domain.TokenPurpose;
import com.misfinanzas.expensetracker.support.Owners;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Simultaneous redemptions of one token: exactly one wins. Not
 * {@code @Transactional}, because each racer needs its own committed transaction.
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:AccountTokenConcurrent;MODE=PostgreSQL;"
        + "DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1")
class AccountTokenConcurrentRedemptionTest {

    private static final String HASH = "9".repeat(64);

    @Autowired
    private AccountTokenRepository tokens;

    @Autowired
    private UserRepository users;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private JdbcTemplate jdbc;

    @AfterEach
    void cleanUp() {
        jdbc.update("DELETE FROM account_token");
        jdbc.update("DELETE FROM users");
    }

    @Test
    void exactlyOneOfManyConcurrentRedemptionsSucceeds() throws Exception {
        long admin = Owners.create(users, "race-admin@example.com");
        tokens.save(AccountToken.invitation(HASH, admin, null, Instant.now(), Instant.now().plusSeconds(3600)));
        int racers = 8;
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(racers);
        try {
            List<Future<Integer>> results = new ArrayList<>();
            for (int i = 0; i < racers; i++) {
                results.add(pool.submit(() -> {
                    start.await();
                    return new TransactionTemplate(transactionManager).execute(
                            status -> tokens.redeem(HASH, TokenPurpose.INVITATION, Instant.now()));
                }));
            }
            start.countDown();
            int redeemed = 0;
            for (Future<Integer> result : results) {
                redeemed += result.get(30, TimeUnit.SECONDS);
            }
            assertThat(redeemed).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }
}
