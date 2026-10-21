package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.service.InstallmentPlan.Installment;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The pure split of an installment purchase: amounts that add up exactly and monthly dates. */
class InstallmentPlanTest {

    private static final LocalDate JAN_31 = LocalDate.of(2026, 1, 31);

    private static List<BigDecimal> amounts(InstallmentPlan plan) {
        return plan.installments().stream().map(Installment::amount).toList();
    }

    private static List<LocalDate> dates(InstallmentPlan plan) {
        return plan.installments().stream().map(Installment::date).toList();
    }

    @Test
    void roundsDownEveryInstallmentButTheLast_whichTakesTheRemainder() {
        InstallmentPlan plan = InstallmentPlan.of(new BigDecimal("100.00"), 3, LocalDate.of(2026, 6, 10), null);

        assertThat(amounts(plan)).containsExactly(new BigDecimal("33.33"), new BigDecimal("33.33"),
                new BigDecimal("33.34"));
    }

    @ParameterizedTest
    @CsvSource({"100.00,3", "0.05,2", "0.02,2", "1000.00,7", "999.99,60", "12.34,5", "0.60,60"})
    void theInstallmentsAlwaysAddUpToTheTotalExactly(String total, int count) {
        InstallmentPlan plan = InstallmentPlan.of(new BigDecimal(total), count, LocalDate.of(2026, 6, 10), null);

        assertThat(plan.installments()).hasSize(count);
        assertThat(amounts(plan).stream().reduce(BigDecimal.ZERO, BigDecimal::add)).isEqualByComparingTo(total);
        assertThat(amounts(plan)).allSatisfy(amount -> {
            assertThat(amount.scale()).isEqualTo(2);
            assertThat(amount).isPositive();
        });
    }

    @Test
    void aTinyTotalPutsTheExtraCentOnTheLastInstallment() {
        InstallmentPlan plan = InstallmentPlan.of(new BigDecimal("0.05"), 2, LocalDate.of(2026, 6, 10), null);

        assertThat(amounts(plan)).containsExactly(new BigDecimal("0.02"), new BigDecimal("0.03"));
    }

    @Test
    void anEvenSplitHasNoRemainder() {
        InstallmentPlan plan = InstallmentPlan.of(new BigDecimal("120"), 12, LocalDate.of(2026, 6, 10), null);

        assertThat(amounts(plan)).containsOnly(new BigDecimal("10.00"));
    }

    @Test
    void aTotalWithMoreThanTwoDecimalsIsRoundedHalfEvenToCentsFirst() {
        InstallmentPlan plan = InstallmentPlan.of(new BigDecimal("10.005"), 2, LocalDate.of(2026, 6, 10), null);

        assertThat(plan.total()).isEqualTo(new BigDecimal("10.00"));
        assertThat(amounts(plan)).containsExactly(new BigDecimal("5.00"), new BigDecimal("5.00"));
    }

    @Test
    void installmentsAreNumberedFromOne() {
        InstallmentPlan plan = InstallmentPlan.of(new BigDecimal("30.00"), 3, LocalDate.of(2026, 6, 10), null);

        assertThat(plan.installments()).extracting(Installment::number).containsExactly(1, 2, 3);
    }

    @Test
    void withoutAStartMonthTheFirstInstallmentFallsOnTheExpenseDate_thenMonthly() {
        InstallmentPlan plan = InstallmentPlan.of(new BigDecimal("30.00"), 3, LocalDate.of(2026, 11, 15), null);

        assertThat(dates(plan)).containsExactly(LocalDate.of(2026, 11, 15), LocalDate.of(2026, 12, 15),
                LocalDate.of(2027, 1, 15));
    }

    @Test
    void withAStartMonthTheFirstInstallmentFallsInThatMonthOnTheExpenseDay() {
        InstallmentPlan plan = InstallmentPlan.of(new BigDecimal("30.00"), 3, LocalDate.of(2026, 6, 10),
                YearMonth.of(2026, 8));

        assertThat(dates(plan)).containsExactly(LocalDate.of(2026, 8, 10), LocalDate.of(2026, 9, 10),
                LocalDate.of(2026, 10, 10));
    }

    @Test
    void theDayIsClampedToShortMonths_butEachMonthStartsFromTheOriginalDay() {
        InstallmentPlan plan = InstallmentPlan.of(new BigDecimal("50.00"), 5, JAN_31, null);

        // 2026 is not a leap year; after February the 31st comes back where the month has one.
        assertThat(dates(plan)).containsExactly(JAN_31, LocalDate.of(2026, 2, 28), LocalDate.of(2026, 3, 31),
                LocalDate.of(2026, 4, 30), LocalDate.of(2026, 5, 31));
    }

    @Test
    void aStartMonthShorterThanTheExpenseDayIsClampedToo() {
        InstallmentPlan plan = InstallmentPlan.of(new BigDecimal("20.00"), 2, LocalDate.of(2027, 12, 31),
                YearMonth.of(2028, 2));

        assertThat(dates(plan)).containsExactly(LocalDate.of(2028, 2, 29), LocalDate.of(2028, 3, 31));
    }

    @Test
    void theFirstDateIsTheSeriesStart() {
        InstallmentPlan plan = InstallmentPlan.of(new BigDecimal("20.00"), 2, LocalDate.of(2026, 6, 10),
                YearMonth.of(2026, 9));

        assertThat(plan.startDate()).isEqualTo(LocalDate.of(2026, 9, 10));
        assertThat(plan.count()).isEqualTo(2);
    }

    @ParameterizedTest
    @CsvSource({"0.01,2", "0.59,60", "0.00,2"})
    void aTotalThatCannotGiveEveryInstallmentACentIsNotSplittable(String total, int count) {
        assertThat(InstallmentPlan.isSplittable(new BigDecimal(total), count)).isFalse();
        assertThatThrownBy(() -> InstallmentPlan.of(new BigDecimal(total), count, LocalDate.of(2026, 6, 10), null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theSmallestSplittableTotalGivesOneCentEach() {
        assertThat(InstallmentPlan.isSplittable(new BigDecimal("0.02"), 2)).isTrue();
        assertThat(InstallmentPlan.isSplittable(new BigDecimal("0.60"), 60)).isTrue();
    }

    @ParameterizedTest
    @CsvSource({"1", "0", "-3", "61"})
    void theCountMustBeBetweenTwoAndSixty(int count) {
        assertThat(InstallmentPlan.isValidCount(count)).isFalse();
        assertThatThrownBy(() -> InstallmentPlan.of(new BigDecimal("100.00"), count, LocalDate.of(2026, 6, 10), null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theBoundsAreInclusive() {
        assertThat(InstallmentPlan.isValidCount(InstallmentPlan.MIN_COUNT)).isTrue();
        assertThat(InstallmentPlan.isValidCount(InstallmentPlan.MAX_COUNT)).isTrue();
        assertThat(InstallmentPlan.MIN_COUNT).isEqualTo(2);
        assertThat(InstallmentPlan.MAX_COUNT).isEqualTo(60);
    }

    @Test
    void everyInstallmentMustFallWithinTheSupportedYears() {
        assertThat(InstallmentPlan.MIN_YEAR).isEqualTo(1900);
        assertThat(InstallmentPlan.MAX_YEAR).isEqualTo(2200);
        LocalDate june = LocalDate.of(2026, 6, 10);

        assertThat(InstallmentPlan.isWithinYears(june, YearMonth.of(1900, 1), 2)).isTrue();
        assertThat(InstallmentPlan.isWithinYears(june, YearMonth.of(2200, 11), 2)).as("Nov + Dec 2200").isTrue();
        assertThat(InstallmentPlan.isWithinYears(june, YearMonth.of(1899, 12), 2)).isFalse();
        assertThat(InstallmentPlan.isWithinYears(june, YearMonth.of(2200, 12), 2)).as("ends in Jan 2201").isFalse();
        assertThat(InstallmentPlan.isWithinYears(june, YearMonth.of(2196, 1), 60)).as("ends in Dec 2200").isTrue();
        assertThat(InstallmentPlan.isWithinYears(june, YearMonth.of(2196, 2), 60)).isFalse();
        assertThat(InstallmentPlan.isWithinYears(LocalDate.of(2200, 12, 1), null, 2))
                .as("without a start month the expense date starts it").isFalse();
        assertThat(InstallmentPlan.isWithinYears(null, null, 2)).isFalse();
    }

    @Test
    void aPlanOutsideTheSupportedYearsIsRejected() {
        assertThatThrownBy(() -> InstallmentPlan.of(new BigDecimal("30.00"), 3, LocalDate.of(2026, 6, 10),
                YearMonth.of(1899, 12))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> InstallmentPlan.of(new BigDecimal("30.00"), 3, LocalDate.of(2200, 12, 31), null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aMissingTotalOrDateIsRejected() {
        assertThatThrownBy(() -> InstallmentPlan.of(null, 3, LocalDate.of(2026, 6, 10), null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> InstallmentPlan.of(new BigDecimal("30.00"), 3, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(InstallmentPlan.isSplittable(null, 3)).isFalse();
    }
}
