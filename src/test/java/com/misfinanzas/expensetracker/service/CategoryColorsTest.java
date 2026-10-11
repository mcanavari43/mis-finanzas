package com.misfinanzas.expensetracker.service;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class CategoryColorsTest {

    @Test
    void aUserWithoutCategoriesGetsTheFirstSlot() {
        assertThat(CategoryColors.leastUsed(Map.of())).isEqualTo(1);
    }

    @Test
    void theLeastUsedSlotWins() {
        Map<Integer, Long> usage = new HashMap<>();
        for (int slot = 1; slot <= 12; slot++) {
            usage.put(slot, 2L);
        }
        usage.put(9, 1L);

        assertThat(CategoryColors.leastUsed(usage)).isEqualTo(9);
    }

    @Test
    void tiesGoToTheLowestSlot_andAnUnusedSlotCountsAsZero() {
        assertThat(CategoryColors.leastUsed(Map.of(1, 1L, 2, 1L, 3, 1L))).isEqualTo(4);
        assertThat(CategoryColors.leastUsed(Map.of(1, 1L, 4, 1L))).isEqualTo(2);
    }

    @Test
    void onceEverySlotIsUsedEquallyItStartsOverAtOne() {
        Map<Integer, Long> usage = new HashMap<>();
        for (int slot = 1; slot <= 12; slot++) {
            usage.put(slot, 3L);
        }

        assertThat(CategoryColors.leastUsed(usage)).isEqualTo(1);
    }

    @Test
    void assigningTwelveInARowGivesTwelveDistinctSlots() {
        Map<Integer, Long> usage = new HashMap<>();
        for (int i = 0; i < 12; i++) {
            usage.merge(CategoryColors.leastUsed(usage), 1L, Long::sum);
        }

        assertThat(usage).hasSize(12).allSatisfy((slot, count) -> assertThat(count).isEqualTo(1L));
    }

    @Test
    void validRecognisesTheTwelveSlotsOnly() {
        assertThat(CategoryColors.isValid(1)).isTrue();
        assertThat(CategoryColors.isValid(12)).isTrue();
        assertThat(CategoryColors.isValid(0)).isFalse();
        assertThat(CategoryColors.isValid(13)).isFalse();
        assertThat(CategoryColors.isValid(null)).isFalse();
    }
}
