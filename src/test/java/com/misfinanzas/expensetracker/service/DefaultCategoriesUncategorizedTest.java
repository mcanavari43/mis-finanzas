package com.misfinanzas.expensetracker.service;

import org.junit.jupiter.api.Test;

import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

/** The "uncategorized" category an ingested expense lands in: one name per language, outside the seeded sets. */
class DefaultCategoriesUncategorizedTest {

    private static final Locale ES = Locale.forLanguageTag("es");
    private static final Locale IT = Locale.forLanguageTag("it");

    @Test
    void theNameFollowsTheLanguageAndDefaultsToSpanish() {
        assertThat(DefaultCategories.uncategorizedFor(ES)).isEqualTo("Sin categoría");
        assertThat(DefaultCategories.uncategorizedFor(IT)).isEqualTo("Senza categoria");
        assertThat(DefaultCategories.uncategorizedFor(Locale.FRENCH)).isEqualTo("Sin categoría");
        assertThat(DefaultCategories.uncategorizedFor(null)).isEqualTo("Sin categoría");
    }

    @Test
    void bothNamesAreLookedUpWithTheTokenLanguageFirst() {
        assertThat(DefaultCategories.uncategorizedNames(ES)).containsExactly("Sin categoría", "Senza categoria");
        assertThat(DefaultCategories.uncategorizedNames(IT)).containsExactly("Senza categoria", "Sin categoría");
    }

    @Test
    void theNamesAreNotPartOfTheSeededSetsWhoseIndexesPairTranslations() {
        assertThat(DefaultCategories.namesFor(ES)).doesNotContain("Sin categoría", "Senza categoria");
        assertThat(DefaultCategories.namesFor(IT)).doesNotContain("Sin categoría", "Senza categoria");
    }
}
