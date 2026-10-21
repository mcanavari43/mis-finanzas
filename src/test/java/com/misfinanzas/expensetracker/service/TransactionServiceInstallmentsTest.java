package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.domain.SeriesKind;
import com.misfinanzas.expensetracker.domain.Transaction;
import com.misfinanzas.expensetracker.domain.TransactionSeries;
import com.misfinanzas.expensetracker.domain.TransactionType;
import com.misfinanzas.expensetracker.repository.TransactionRepository;
import com.misfinanzas.expensetracker.repository.TransactionSeriesRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Expenses paid in installments: created as one series in one database transaction, deleted with a scope. */
@ExtendWith(MockitoExtension.class)
class TransactionServiceInstallmentsTest {

    private static final long USER = 7L;
    private static final long SERIES_ID = 40L;

    @Mock
    private TransactionRepository transactionRepository;

    @Mock
    private CategoryNormalizer categoryNormalizer;

    @Mock
    private TransactionSeriesRepository seriesRepository;

    @Mock
    private PlatformTransactionManager transactionManager;

    private TransactionService service() {
        return new TransactionService(transactionRepository, categoryNormalizer, seriesRepository, transactionManager);
    }

    private static TransactionCommand tv(String amount, LocalDate date) {
        return new TransactionCommand(new BigDecimal(amount), "EUR", date, " TV Samsung ", 3L, null);
    }

    private void savesReturnTheirArgument() {
        when(seriesRepository.save(any())).thenAnswer(invocation -> {
            TransactionSeries series = invocation.getArgument(0);
            ReflectionTestUtils.setField(series, "id", SERIES_ID);
            return series;
        });
        when(transactionRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
    }

    @Test
    void saveInstallments_createsTheSeriesAndOneExpensePerMonth_thatAddUpToTheTotal() {
        Category home = new Category(USER, "Hogar", "hogar");
        when(categoryNormalizer.find(USER, 3L)).thenReturn(home);
        savesReturnTheirArgument();

        List<Transaction> installments = service().saveInstallments(USER, TransactionType.EXPENSE, tv("100.00", LocalDate.of(2026, 1, 31)), 3,
                null);

        assertThat(installments).extracting(Transaction::getInstallmentNumber).containsExactly(1, 2, 3);
        assertThat(installments).extracting(Transaction::getAmount).containsExactly(new BigDecimal("33.33"),
                new BigDecimal("33.33"), new BigDecimal("33.34"));
        assertThat(installments).extracting(Transaction::getDate).containsExactly(LocalDate.of(2026, 1, 31),
                LocalDate.of(2026, 2, 28), LocalDate.of(2026, 3, 31));
        assertThat(installments).allSatisfy(tx -> {
            assertThat(tx.getUserId()).isEqualTo(USER);
            assertThat(tx.getType()).isEqualTo(TransactionType.EXPENSE);
            assertThat(tx.getConcept()).as("the concept stays the user's text").isEqualTo("TV Samsung");
            assertThat(tx.getCurrency()).isEqualTo("EUR");
            assertThat(tx.getCategory()).isSameAs(home);
            assertThat(tx.getSeries().getId()).isEqualTo(SERIES_ID);
        });
        TransactionSeries series = installments.getFirst().getSeries();
        assertThat(series.getUserId()).isEqualTo(USER);
        assertThat(series.getKind()).isEqualTo(SeriesKind.INSTALLMENT);
        assertThat(series.getTotalAmount()).isEqualByComparingTo("100.00");
        assertThat(series.getInstallmentCount()).isEqualTo(3);
        assertThat(series.getStartDate()).isEqualTo(LocalDate.of(2026, 1, 31));
        verify(categoryNormalizer, times(1)).find(USER, 3L);
    }

    @Test
    void saveInstallments_withAStartMonth_startsThereAndRecordsTheFirstDate() {
        when(categoryNormalizer.find(USER, 3L)).thenReturn(new Category(USER, "Hogar", "hogar"));
        savesReturnTheirArgument();

        List<Transaction> installments = service().saveInstallments(USER, TransactionType.EXPENSE, tv("50.00", LocalDate.of(2026, 6, 10)), 2,
                YearMonth.of(2026, 9));

        assertThat(installments).extracting(Transaction::getDate).containsExactly(LocalDate.of(2026, 9, 10),
                LocalDate.of(2026, 10, 10));
        assertThat(installments.getFirst().getSeries().getStartDate()).isEqualTo(LocalDate.of(2026, 9, 10));
    }

    @Test
    void saveInstallments_runsInOneDatabaseTransaction_seriesFirst() {
        when(categoryNormalizer.find(USER, 3L)).thenReturn(new Category(USER, "Hogar", "hogar"));
        savesReturnTheirArgument();

        service().saveInstallments(USER, TransactionType.EXPENSE, tv("30.00", LocalDate.of(2026, 6, 10)), 3, null);

        InOrder order = inOrder(transactionManager, seriesRepository, transactionRepository);
        order.verify(transactionManager).getTransaction(any());
        order.verify(seriesRepository).save(any());
        order.verify(transactionRepository, times(3)).save(any());
        order.verify(transactionManager).commit(any());
    }

    @Test
    void saveInstallments_aRepositoryFailureRollsEverythingBack() {
        when(categoryNormalizer.find(USER, 3L)).thenReturn(new Category(USER, "Hogar", "hogar"));
        when(seriesRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(transactionRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0))
                .thenThrow(new IllegalStateException("database down"));

        assertThatThrownBy(() -> service().saveInstallments(USER, TransactionType.EXPENSE, tv("30.00", LocalDate.of(2026, 6, 10)), 3, null))
                .isInstanceOf(IllegalStateException.class);

        verify(transactionManager).rollback(any());
        verify(transactionManager, never()).commit(any());
    }

    @Test
    void saveInstallments_rejectsAnInvalidPlanBeforeWritingAnything() {
        TransactionService service = service();

        assertThatThrownBy(() -> service.saveInstallments(USER, TransactionType.EXPENSE, tv("100.00", LocalDate.of(2026, 6, 10)), 1, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.saveInstallments(USER, TransactionType.EXPENSE, tv("100.00", LocalDate.of(2026, 6, 10)), 61, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.saveInstallments(USER, TransactionType.EXPENSE, tv("0.01", LocalDate.of(2026, 6, 10)), 2, null))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(transactionRepository, seriesRepository, categoryNormalizer, transactionManager);
    }

    @Test
    void saveInstallments_rejectsAPlanOutsideTheSupportedYears_beforeWritingAnything() {
        TransactionService service = service();

        assertThatThrownBy(() -> service.saveInstallments(USER, TransactionType.EXPENSE, tv("30.00", LocalDate.of(2026, 6, 10)), 3,
                YearMonth.of(1899, 12))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.saveInstallments(USER, TransactionType.EXPENSE, tv("30.00", LocalDate.of(2026, 6, 10)), 3,
                YearMonth.of(2200, 11))).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(transactionRepository, seriesRepository, categoryNormalizer, transactionManager);
    }

    @Test
    void saveInstallments_stillRequiresACategory() {
        TransactionCommand noCategory = new TransactionCommand(new BigDecimal("30.00"), "EUR",
                LocalDate.of(2026, 6, 10), "TV", null, null);

        assertThatThrownBy(() -> service().saveInstallments(USER, TransactionType.EXPENSE, noCategory, 3, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("category is required");
        verifyNoInteractions(transactionRepository, seriesRepository);
    }

    @Test
    void saveInstallments_ofAnIncome_savesIncomesWithoutACategory() {
        savesReturnTheirArgument();
        TransactionCommand service = new TransactionCommand(new BigDecimal("900.00"), "EUR",
                LocalDate.of(2026, 6, 10), "Web service", null, null);

        List<Transaction> installments = service().saveInstallments(USER, TransactionType.INCOME, service, 3, null);

        assertThat(installments).hasSize(3).allSatisfy(income -> {
            assertThat(income.getType()).isEqualTo(TransactionType.INCOME);
            assertThat(income.getCategory()).isNull();
            assertThat(income.getAmount()).isEqualByComparingTo("300.00");
        });
        verifyNoInteractions(categoryNormalizer);
    }

    // ---------- delete ----------

    private Transaction installment(int number, int count) {
        TransactionSeries series = TransactionSeries.installments(USER, new BigDecimal("120.00"), count,
                LocalDate.of(2026, 1, 10));
        ReflectionTestUtils.setField(series, "id", SERIES_ID);
        return new Transaction(USER, TransactionType.EXPENSE, BigDecimal.TEN, "EUR", LocalDate.of(2026, 1, 10), "TV",
                null, series, number);
    }

    private void seriesLocks(Transaction installment) {
        when(seriesRepository.findForUpdateByIdAndUserId(SERIES_ID, USER))
                .thenReturn(Optional.of(installment.getSeries()));
    }

    @Test
    void deleteOnlyThis_removesThatInstallment_thenDeletesTheSeriesOnlyIfEmpty_inOneStatement() {
        Transaction third = installment(3, 12);
        when(transactionRepository.findByIdAndUserId(5L, USER)).thenReturn(Optional.of(third));
        seriesLocks(third);
        when(transactionRepository.deleteByIdAndUserId(5L, USER)).thenReturn(1);

        service().delete(USER, 5L, DeleteScope.ONLY_THIS);

        verify(transactionRepository).deleteByIdAndUserId(5L, USER);
        verify(transactionRepository, never()).deleteSeriesFrom(anyLong(), anyLong(), anyInt());
        // No count-then-delete: the database decides atomically whether the series is empty.
        verify(seriesRepository).deleteEmptyByIdAndUserId(SERIES_ID, USER);
    }

    @Test
    void deleteThisAndFollowing_removesFromThatPositionOn() {
        Transaction third = installment(3, 12);
        when(transactionRepository.findByIdAndUserId(5L, USER)).thenReturn(Optional.of(third));
        seriesLocks(third);
        when(transactionRepository.deleteSeriesFrom(USER, SERIES_ID, 3)).thenReturn(10);

        service().delete(USER, 5L, DeleteScope.THIS_AND_FOLLOWING);

        verify(transactionRepository).deleteSeriesFrom(USER, SERIES_ID, 3);
        verify(transactionRepository, never()).deleteByIdAndUserId(anyLong(), anyLong());
        verify(seriesRepository).deleteEmptyByIdAndUserId(SERIES_ID, USER);
    }

    @Test
    void deletingAnInstallmentLocksTheSeriesFirst_thenDeletesRows_thenTheEmptySeries_inOneTransaction() {
        Transaction first = installment(1, 12);
        when(transactionRepository.findByIdAndUserId(5L, USER)).thenReturn(Optional.of(first));
        seriesLocks(first);
        when(transactionRepository.deleteSeriesFrom(USER, SERIES_ID, 1)).thenReturn(12);
        when(seriesRepository.deleteEmptyByIdAndUserId(SERIES_ID, USER)).thenReturn(1);

        service().delete(USER, 5L, DeleteScope.THIS_AND_FOLLOWING);

        // Two concurrent deletes of the last two installments serialize on the series row lock, so the second
        // one sees the first one's delete and removes the series instead of leaving it orphaned.
        InOrder order = inOrder(transactionManager, transactionRepository, seriesRepository);
        order.verify(transactionManager).getTransaction(any());
        order.verify(seriesRepository).findForUpdateByIdAndUserId(SERIES_ID, USER);
        order.verify(transactionRepository).deleteSeriesFrom(USER, SERIES_ID, 1);
        order.verify(seriesRepository).deleteEmptyByIdAndUserId(SERIES_ID, USER);
        order.verify(transactionManager).commit(any());
    }

    @Test
    void deleteOnlyThis_ofTheLastOneLeft_asksForTheEmptySeriesToGoToo() {
        Transaction last = installment(12, 12);
        when(transactionRepository.findByIdAndUserId(5L, USER)).thenReturn(Optional.of(last));
        seriesLocks(last);
        when(transactionRepository.deleteByIdAndUserId(5L, USER)).thenReturn(1);
        when(seriesRepository.deleteEmptyByIdAndUserId(SERIES_ID, USER)).thenReturn(1);

        service().delete(USER, 5L);

        verify(seriesRepository).deleteEmptyByIdAndUserId(SERIES_ID, USER);
    }

    @Test
    void deleteThisAndFollowing_ofAPlainTransaction_deletesJustThatRow() {
        Transaction plain = new Transaction(USER, TransactionType.EXPENSE, BigDecimal.TEN, "EUR",
                LocalDate.of(2026, 1, 10), "Cine", null);
        when(transactionRepository.findByIdAndUserId(5L, USER)).thenReturn(Optional.of(plain));
        when(transactionRepository.deleteByIdAndUserId(5L, USER)).thenReturn(1);

        service().delete(USER, 5L, DeleteScope.THIS_AND_FOLLOWING);

        verify(transactionRepository).deleteByIdAndUserId(5L, USER);
        verify(transactionRepository, never()).deleteSeriesFrom(anyLong(), anyLong(), anyInt());
        verifyNoInteractions(seriesRepository);
    }
}
