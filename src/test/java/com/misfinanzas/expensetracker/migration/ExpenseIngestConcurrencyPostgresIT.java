package com.misfinanzas.expensetracker.migration;

import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.support.ExpenseIngestRaces;
import com.misfinanzas.expensetracker.support.Owners;
import com.misfinanzas.expensetracker.support.PostgresContainerConfig;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.sql.SQLException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The ingest races on a real PostgreSQL, where {@code SELECT ... FOR UPDATE} on the owner's row is what serialises
 * them, plus the two facts the retry in {@code ExpenseIngestService.ingest} depends on: that
 * {@code UserRepository.findForUpdateById} really takes a row lock, and that a lock that cannot be had surfaces as
 * a {@link PessimisticLockingFailureException}. Skipped when Docker is not available.
 */
@Tag("postgres")
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@Import(PostgresContainerConfig.class)
class ExpenseIngestConcurrencyPostgresIT extends ExpenseIngestRaces {

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private JdbcTemplate database;

    /** Holds the owner's row lock until released, in a thread of its own. */
    private CompletableFuture<Void> holdLock(long owner, CountDownLatch locked, CountDownLatch release) {
        return CompletableFuture.runAsync(() -> new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            userRepository.findForUpdateById(owner);
            locked.countDown();
            try {
                release.await(30, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }));
    }

    @Test
    void findForUpdateByIdTakesARowLockThatAnotherTransactionCannotGet() throws Exception {
        long owner = Owners.create(userRepository, "locked@example.com");
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CompletableFuture<Void> holder = holdLock(owner, locked, release);
        try {
            assertThat(locked.await(30, TimeUnit.SECONDS)).isTrue();

            // NOWAIT fails at once if another transaction holds the row: proof the lock clause reached PostgreSQL.
            // JdbcTemplate leaves 55P03 (lock_not_available) uncategorized, so the SQL state is what is checked.
            assertThatThrownBy(() -> database.queryForList("SELECT id FROM users WHERE id = ? FOR UPDATE NOWAIT",
                    owner)).isInstanceOfSatisfying(DataAccessException.class, e -> assertThat(e.getMostSpecificCause())
                    .isInstanceOfSatisfying(SQLException.class, sql -> assertThat(sql.getSQLState()).isEqualTo("55P03")));
        } finally {
            release.countDown();
            holder.get(30, TimeUnit.SECONDS);
        }
    }

    @Test
    void aLockThatTimesOutSurfacesAsAPessimisticLockingFailure() throws Exception {
        long owner = Owners.create(userRepository, "timeout@example.com");
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CompletableFuture<Void> holder = holdLock(owner, locked, release);
        try {
            assertThat(locked.await(30, TimeUnit.SECONDS)).isTrue();

            assertThatThrownBy(() -> new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
                database.execute("SET LOCAL lock_timeout = '300ms'");
                userRepository.findForUpdateById(owner);
            })).isInstanceOf(PessimisticLockingFailureException.class);
        } finally {
            release.countDown();
            holder.get(30, TimeUnit.SECONDS);
        }
    }
}
