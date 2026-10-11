package com.misfinanzas.expensetracker.service;

import java.util.Map;

/**
 * The twelve colour slots a category can have. A slot is an index into the {@code --cat-1} ... {@code --cat-12}
 * colours of app.css (rendered through the {@code .cat-swatch-N} classes and read by app.js for the chart), so
 * a category keeps its colour across months and charts while the palette follows the light and dark themes.
 */
public final class CategoryColors {

    public static final int SLOTS = 12;

    private CategoryColors() {
    }

    /**
     * The slot for a new category: the one the user's categories use least, ties going to the lowest index.
     * A user's first twelve categories therefore all get different colours.
     *
     * @param usage number of the user's categories per slot; a slot that is absent counts as unused
     */
    public static int leastUsed(Map<Integer, Long> usage) {
        int best = 1;
        long bestCount = Long.MAX_VALUE;
        for (int slot = 1; slot <= SLOTS; slot++) {
            long count = usage.getOrDefault(slot, 0L);
            if (count < bestCount) {
                best = slot;
                bestCount = count;
            }
        }
        return best;
    }

    public static boolean isValid(Integer slot) {
        return slot != null && slot >= 1 && slot <= SLOTS;
    }
}
