package com.misfinanzas.expensetracker.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;

/**
 * How an expense paid in installments is split: pure calculation, no persistence.
 *
 * <p>Amounts: the total is first rounded to cents (HALF_EVEN), then every installment but the last is
 * {@code total / count} rounded DOWN to cents, and the last one takes the remainder, so the installments always
 * add up to the total exactly (100.00 in 3 is 33.33, 33.33, 33.34). Every installment must be at least one
 * cent, so a total smaller than {@code count} cents cannot be split.
 *
 * <p>Dates: one installment per month. The first falls on the expense date, or, when a start month is given, in
 * that month on the expense's day of the month. A day the month does not have is clamped to its last day, always
 * from the original day: an expense on the 31st falls on Feb 28 and then on Mar 31, not Mar 28. Every installment
 * must fall within the years the ledger shows, {@value #MIN_YEAR}-{@value #MAX_YEAR} (the bounds of the web
 * layer's PeriodResolver; a test keeps them equal).
 *
 * @param total        the total, in cents
 * @param installments the installments in order, numbered from 1
 */
public record InstallmentPlan(BigDecimal total, List<Installment> installments) {

    public static final int MIN_COUNT = 2;
    public static final int MAX_COUNT = 60;
    public static final int MIN_YEAR = 1900;
    public static final int MAX_YEAR = 2200;

    private static final int CENTS = 2;

    public InstallmentPlan {
        installments = List.copyOf(installments);
    }

    /** One installment: its 1-based position, amount and date. */
    public record Installment(int number, BigDecimal amount, LocalDate date) {
    }

    /**
     * The plan for {@code total} in {@code count} monthly installments.
     *
     * @param startMonth the month of the first installment, or {@code null} for the month of {@code expenseDate}
     * @throws IllegalArgumentException when the count is out of range or the total cannot give a cent to each
     */
    public static InstallmentPlan of(BigDecimal total, int count, LocalDate expenseDate, YearMonth startMonth) {
        if (!isValidCount(count)) {
            throw new IllegalArgumentException("installment count must be between " + MIN_COUNT + " and "
                    + MAX_COUNT + ": " + count);
        }
        if (!isSplittable(total, count)) {
            throw new IllegalArgumentException("the total cannot give every installment at least one cent");
        }
        if (expenseDate == null) {
            throw new IllegalArgumentException("the expense date is required");
        }
        if (!isWithinYears(expenseDate, startMonth, count)) {
            throw new IllegalArgumentException("every installment must fall between " + MIN_YEAR + " and "
                    + MAX_YEAR);
        }
        BigDecimal cents = toCents(total);
        BigDecimal regular = cents.divide(BigDecimal.valueOf(count), CENTS, RoundingMode.DOWN);
        BigDecimal last = cents.subtract(regular.multiply(BigDecimal.valueOf(count - 1L)));
        YearMonth first = startMonth != null ? startMonth : YearMonth.from(expenseDate);
        int day = expenseDate.getDayOfMonth();

        List<Installment> installments = new ArrayList<>(count);
        for (int index = 0; index < count; index++) {
            YearMonth month = first.plusMonths(index);
            LocalDate date = month.atDay(Math.min(day, month.lengthOfMonth()));
            installments.add(new Installment(index + 1, index == count - 1 ? last : regular, date));
        }
        return new InstallmentPlan(cents, installments);
    }

    public static boolean isValidCount(int count) {
        return count >= MIN_COUNT && count <= MAX_COUNT;
    }

    /**
     * True when the first installment (in {@code startMonth}, or the month of {@code expenseDate} without one) and
     * the last of {@code count} monthly installments both fall within {@value #MIN_YEAR}-{@value #MAX_YEAR}.
     */
    public static boolean isWithinYears(LocalDate expenseDate, YearMonth startMonth, int count) {
        if (expenseDate == null && startMonth == null) {
            return false;
        }
        YearMonth first = startMonth != null ? startMonth : YearMonth.from(expenseDate);
        YearMonth last = first.plusMonths(Math.max(count, 1) - 1L);
        return first.getYear() >= MIN_YEAR && last.getYear() <= MAX_YEAR;
    }

    /** True when {@code total} gives every one of {@code count} installments at least one cent. */
    public static boolean isSplittable(BigDecimal total, int count) {
        if (total == null || count <= 0) {
            return false;
        }
        return toCents(total).divide(BigDecimal.valueOf(count), CENTS, RoundingMode.DOWN).signum() > 0;
    }

    public int count() {
        return installments.size();
    }

    /** The date of the first installment: where the series starts. */
    public LocalDate startDate() {
        return installments.getFirst().date();
    }

    private static BigDecimal toCents(BigDecimal amount) {
        return amount.setScale(CENTS, RoundingMode.HALF_EVEN);
    }
}
