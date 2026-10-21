package com.misfinanzas.expensetracker.repository;

import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.domain.SeriesKind;
import com.misfinanzas.expensetracker.domain.Transaction;
import com.misfinanzas.expensetracker.domain.TransactionSeries;
import com.misfinanzas.expensetracker.domain.TransactionType;
import com.misfinanzas.expensetracker.support.Owners;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Installment series and their transactions, always scoped to the owner. */
@DataJpaTest
class TransactionSeriesRepositoryTest {

    @Autowired
    private TransactionSeriesRepository seriesRepository;

    @Autowired
    private TransactionRepository transactionRepository;

    @Autowired
    private CategoryRepository categoryRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private EntityManager entityManager;

    private long owner;
    private long other;
    private Category category;

    @BeforeEach
    void twoUsers() {
        owner = Owners.create(userRepository, "owner@example.com");
        other = Owners.create(userRepository, "other@example.com");
        category = categoryRepository.save(new Category(owner, "Hogar", "hogar"));
    }

    private TransactionSeries seriesOf(int count) {
        TransactionSeries series = seriesRepository.save(TransactionSeries.installments(owner,
                new BigDecimal("30.00"), count, LocalDate.of(2026, 6, 10)));
        for (int number = 1; number <= count; number++) {
            transactionRepository.save(new Transaction(owner, TransactionType.EXPENSE, new BigDecimal("10.00"), "EUR",
                    LocalDate.of(2026, 5 + number, 10), "TV", category, series, number));
        }
        entityManager.flush();
        entityManager.clear();
        return series;
    }

    @Test
    void anInstallmentKeepsItsSeriesAndPosition() {
        TransactionSeries series = seriesOf(3);

        List<Transaction> ledger = transactionRepository.findByUserIdAndDateBetweenOrderByDateDescIdDesc(owner,
                LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31));

        assertThat(ledger).extracting(Transaction::getInstallmentNumber).containsExactly(3, 2, 1);
        assertThat(ledger).allSatisfy(tx -> {
            assertThat(tx.getSeries().getId()).isEqualTo(series.getId());
            assertThat(tx.getSeries().getInstallmentCount()).isEqualTo(3);
            assertThat(tx.isInstallment()).isTrue();
        });
        TransactionSeries stored = seriesRepository.findByIdAndUserId(series.getId(), owner).orElseThrow();
        assertThat(stored.getKind()).isEqualTo(SeriesKind.INSTALLMENT);
        assertThat(stored.getTotalAmount()).isEqualByComparingTo("30.00");
        assertThat(stored.getStartDate()).isEqualTo(LocalDate.of(2026, 6, 10));
        assertThat(stored.getUserId()).isEqualTo(owner);
        assertThat(stored.getCreatedAt()).isNotNull();
    }

    @Test
    void aPlainTransactionIsNoInstallment() {
        Transaction plain = transactionRepository.save(new Transaction(owner, TransactionType.EXPENSE,
                BigDecimal.TEN, "EUR", LocalDate.of(2026, 6, 1), "Cine", category));

        assertThat(plain.isInstallment()).isFalse();
        assertThat(plain.getSeries()).isNull();
        assertThat(plain.getInstallmentNumber()).isNull();
    }

    private int installmentsLeft(TransactionSeries series) {
        return (int) transactionRepository.findByUserIdAndDateBetweenOrderByDateDescIdDesc(owner,
                        LocalDate.of(2026, 1, 1), LocalDate.of(2027, 12, 31)).stream()
                .filter(tx -> tx.isInstallment() && tx.getSeries().getId().equals(series.getId()))
                .count();
    }

    @Test
    void deletingFromAPositionRemovesThatInstallmentAndTheFollowingOnes() {
        TransactionSeries series = seriesOf(4);

        assertThat(transactionRepository.deleteSeriesFrom(owner, series.getId(), 3)).isEqualTo(2);

        assertThat(installmentsLeft(series)).isEqualTo(2);
    }

    @Test
    void anotherUserCannotSeeLockOrDeleteTheSeries() {
        TransactionSeries series = seriesOf(2);

        assertThat(seriesRepository.findByIdAndUserId(series.getId(), other)).isEmpty();
        assertThat(seriesRepository.findForUpdateByIdAndUserId(series.getId(), other)).isEmpty();
        assertThat(transactionRepository.deleteSeriesFrom(other, series.getId(), 1)).isZero();
        transactionRepository.deleteSeriesFrom(owner, series.getId(), 1);
        assertThat(seriesRepository.deleteEmptyByIdAndUserId(series.getId(), other))
                .as("even an empty series is only deleted by its owner").isZero();

        assertThat(seriesRepository.findByIdAndUserId(series.getId(), owner)).isPresent();
    }

    @Test
    void theOwnerCanLockTheSeriesRow() {
        TransactionSeries series = seriesOf(2);

        assertThat(seriesRepository.findForUpdateByIdAndUserId(series.getId(), owner))
                .hasValueSatisfying(locked -> assertThat(locked.getId()).isEqualTo(series.getId()));
    }

    @Test
    void aSeriesWithInstallmentsLeftIsNotDeleted() {
        TransactionSeries series = seriesOf(3);
        transactionRepository.deleteSeriesFrom(owner, series.getId(), 2);

        assertThat(seriesRepository.deleteEmptyByIdAndUserId(series.getId(), owner)).isZero();
        assertThat(seriesRepository.findByIdAndUserId(series.getId(), owner)).isPresent();
    }

    @Test
    void anEmptySeriesIsDeletedByItsOwnerInOneStatement() {
        TransactionSeries series = seriesOf(2);
        transactionRepository.deleteSeriesFrom(owner, series.getId(), 1);

        assertThat(seriesRepository.deleteEmptyByIdAndUserId(series.getId(), owner)).isEqualTo(1);
        assertThat(seriesRepository.findByIdAndUserId(series.getId(), owner)).isEmpty();
    }

    @Test
    void anotherUsersInstallmentsCannotKeepTheSeriesAlive_onlyItsOwn() {
        // The NOT EXISTS looks at the series' own installments; there is no way to point another user's row at it
        // (composite FK), so an empty series of the owner is deleted whatever other users hold.
        TransactionSeries series = seriesOf(1 + 1);
        Category theirs = categoryRepository.save(new Category(other, "Hogar", "hogar"));
        transactionRepository.save(new Transaction(other, TransactionType.EXPENSE, BigDecimal.ONE, "EUR",
                LocalDate.of(2026, 6, 10), "Theirs", theirs));
        transactionRepository.deleteSeriesFrom(owner, series.getId(), 1);

        assertThat(seriesRepository.deleteEmptyByIdAndUserId(series.getId(), owner)).isEqualTo(1);
    }
}
