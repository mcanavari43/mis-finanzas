package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.service.TransactionService.CategoryBreakdown;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * The dashboard's category doughnut for one currency: at most {@value #MAX_SLICES} slices, so every slice
 * keeps a readable colour. Up to eight categories are all shown; with more, the seven largest are shown and
 * the rest are summed into one "Others" slice (neutral colour, {@link CategoryBreakdown#other()}).
 *
 * <p>When grouping, the user's own category named like the "Others" label (e.g. the default "Otros") joins
 * the Others slice instead of showing as a second slice with the same name. Percentages come from the full
 * breakdown, which adds up to exactly 100, so the slices still add up to exactly 100.
 *
 * @param slices  what the chart and its legend show, largest first, Others last
 * @param all     every category, largest first (the "see all" list)
 * @param grouped whether an Others slice exists
 */
public record CategoryChart(List<CategoryBreakdown> slices, List<CategoryBreakdown> all, boolean grouped) {

    public static final int MAX_SLICES = 8;

    private static final Comparator<CategoryBreakdown> LARGEST_FIRST = Comparator
            .comparing(CategoryBreakdown::amount, Comparator.reverseOrder())
            .thenComparing(row -> row.categoryName().toLowerCase(Locale.ROOT));

    public static CategoryChart of(List<CategoryBreakdown> breakdown, String othersLabel) {
        List<CategoryBreakdown> all = breakdown.stream().sorted(LARGEST_FIRST).toList();
        if (all.size() <= MAX_SLICES) {
            return new CategoryChart(all, all, false);
        }
        String othersKey = CategoryNormalizer.normalize(othersLabel);
        List<CategoryBreakdown> slices = new ArrayList<>(MAX_SLICES);
        BigDecimal restAmount = BigDecimal.ZERO;
        BigDecimal restPercentage = BigDecimal.ZERO;
        for (CategoryBreakdown row : all) {
            boolean namedLikeOthers = CategoryNormalizer.normalize(row.categoryName()).equals(othersKey);
            if (slices.size() < MAX_SLICES - 1 && !namedLikeOthers) {
                slices.add(row);
            } else {
                restAmount = restAmount.add(row.amount());
                restPercentage = restPercentage.add(row.percentage());
            }
        }
        slices.add(new CategoryBreakdown(othersLabel, restAmount, restPercentage, 0, true));
        return new CategoryChart(List.copyOf(slices), all, true);
    }
}
