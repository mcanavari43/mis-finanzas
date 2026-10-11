package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.service.TransactionService.CategoryBreakdown;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** The dashboard doughnut: at most eight slices, the seven largest categories and one "Others". */
class CategoryChartTest {

    private static final String OTHERS = "Otros";

    /** {@code count} categories C1..Cn with amounts n..1 (C1 largest) and slots cycling 1..12. */
    private static List<CategoryBreakdown> categories(int count) {
        List<CategoryBreakdown> rows = new ArrayList<>();
        BigDecimal total = BigDecimal.valueOf((long) count * (count + 1) / 2);
        for (int i = 1; i <= count; i++) {
            BigDecimal amount = BigDecimal.valueOf(count - i + 1);
            rows.add(new CategoryBreakdown("C" + i, amount,
                    amount.multiply(BigDecimal.valueOf(100)).divide(total, 2, java.math.RoundingMode.DOWN),
                    (i - 1) % 12 + 1));
        }
        // Make the percentages add up to exactly 100, as the service guarantees.
        BigDecimal sum = rows.stream().map(CategoryBreakdown::percentage).reduce(BigDecimal.ZERO, BigDecimal::add);
        CategoryBreakdown first = rows.get(0);
        rows.set(0, new CategoryBreakdown(first.categoryName(), first.amount(),
                first.percentage().add(BigDecimal.valueOf(100).subtract(sum)), first.colorSlot()));
        return rows;
    }

    private static BigDecimal percentageSum(List<CategoryBreakdown> rows) {
        return rows.stream().map(CategoryBreakdown::percentage).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    @Test
    void fewerThanEightCategoriesAreAllShown_withoutOthers_largestFirst() {
        List<CategoryBreakdown> rows = new ArrayList<>(categories(5));
        java.util.Collections.reverse(rows);

        CategoryChart chart = CategoryChart.of(rows, OTHERS);

        assertThat(chart.grouped()).isFalse();
        assertThat(chart.slices()).extracting(CategoryBreakdown::categoryName)
                .containsExactly("C1", "C2", "C3", "C4", "C5");
        assertThat(chart.slices()).noneMatch(CategoryBreakdown::other);
        assertThat(chart.all()).isEqualTo(chart.slices());
    }

    @Test
    void exactlyEightCategoriesAreAllShown_withoutOthers() {
        CategoryChart chart = CategoryChart.of(categories(8), OTHERS);

        assertThat(chart.grouped()).isFalse();
        assertThat(chart.slices()).hasSize(8).noneMatch(CategoryBreakdown::other);
        assertThat(chart.slices()).extracting(CategoryBreakdown::colorSlot).containsExactly(1, 2, 3, 4, 5, 6, 7, 8);
    }

    @Test
    void nineOrMoreCategoriesShowTheSevenLargestAndOneOthersSliceSummingTheRest() {
        List<CategoryBreakdown> rows = categories(10);

        CategoryChart chart = CategoryChart.of(rows, OTHERS);

        assertThat(chart.grouped()).isTrue();
        assertThat(chart.slices()).hasSize(8);
        assertThat(chart.slices().subList(0, 7)).extracting(CategoryBreakdown::categoryName)
                .containsExactly("C1", "C2", "C3", "C4", "C5", "C6", "C7");
        CategoryBreakdown others = chart.slices().get(7);
        assertThat(others.other()).isTrue();
        assertThat(others.categoryName()).isEqualTo(OTHERS);
        assertThat(others.amount()).isEqualByComparingTo("6"); // C8 + C9 + C10 = 3 + 2 + 1
        assertThat(others.percentage()).isEqualByComparingTo(percentageSum(rows.subList(7, 10)));
        assertThat(percentageSum(chart.slices())).isEqualByComparingTo("100.00");
        assertThat(chart.all()).hasSize(10).noneMatch(CategoryBreakdown::other);
        assertThat(percentageSum(chart.all())).isEqualByComparingTo("100.00");
    }

    @Test
    void manyCategoriesStillAddUpToOneHundred() {
        CategoryChart chart = CategoryChart.of(categories(23), OTHERS);

        assertThat(chart.slices()).hasSize(8);
        assertThat(percentageSum(chart.slices())).isEqualByComparingTo("100.00");
    }

    @Test
    void tiesOnAmountAreOrderedByName() {
        List<CategoryBreakdown> rows = List.of(
                new CategoryBreakdown("Ocio", new BigDecimal("10"), new BigDecimal("50.00"), 1),
                new CategoryBreakdown("Casa", new BigDecimal("10"), new BigDecimal("50.00"), 2));

        assertThat(CategoryChart.of(rows, OTHERS).slices()).extracting(CategoryBreakdown::categoryName)
                .containsExactly("Casa", "Ocio");
    }

    @Test
    void whenGrouping_theUsersOwnOthersCategoryJoinsTheOthersSlice() {
        List<CategoryBreakdown> rows = new ArrayList<>(categories(9));
        CategoryBreakdown largest = rows.get(0);
        rows.set(0, new CategoryBreakdown("otros", largest.amount(), largest.percentage(), largest.colorSlot()));

        CategoryChart chart = CategoryChart.of(rows, OTHERS);

        assertThat(chart.slices()).extracting(CategoryBreakdown::categoryName)
                .containsExactly("C2", "C3", "C4", "C5", "C6", "C7", "C8", OTHERS);
        assertThat(chart.slices().get(7).amount()).isEqualByComparingTo(largest.amount().add(BigDecimal.ONE));
        assertThat(percentageSum(chart.slices())).isEqualByComparingTo("100.00");
    }

    @Test
    void noExpensesMeansAnEmptyChart() {
        CategoryChart chart = CategoryChart.of(List.of(), OTHERS);

        assertThat(chart.slices()).isEmpty();
        assertThat(chart.grouped()).isFalse();
    }
}
