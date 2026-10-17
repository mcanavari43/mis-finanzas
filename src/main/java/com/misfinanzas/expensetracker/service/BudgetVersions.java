package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.domain.CategoryBudget;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Picks the budget in force from the versions of a currency: the one with the greatest {@code effective_from}
 * of its category among those that started on or before the month asked for. A tombstone (no limit) is a
 * version like any other: it is in force, and it says "no budget".
 */
final class BudgetVersions {

    private BudgetVersions() {
    }

    /**
     * The latest version of each category, tombstones included, by category id.
     *
     * @param startedByMonth the versions that started on or before the month, in any order
     */
    static Map<Long, CategoryBudget> inForce(List<CategoryBudget> startedByMonth) {
        Map<Long, CategoryBudget> latest = new HashMap<>();
        for (CategoryBudget version : startedByMonth) {
            latest.merge(version.getCategory().getId(), version, (current, other) ->
                    other.getEffectiveFrom().isAfter(current.getEffectiveFrom()) ? other : current);
        }
        return latest;
    }
}
