package com.misfinanzas.expensetracker.service;

import java.util.List;
import java.util.Locale;

/**
 * The categories a new account starts with, in the account's language. Italian
 * accounts get the Italian set; every other language (and an unknown one) gets
 * the Spanish set, the application's default language.
 *
 * <p>The discretionary names the insights look for by default
 * ({@code insights.discretionary-categories}) are part of both sets.
 */
public final class DefaultCategories {

    /** The language used when the account's language is unknown (e.g. the bootstrapped admin). */
    public static final Locale DEFAULT_LOCALE = Locale.forLanguageTag("es");

    private static final List<String> SPANISH = List.of("Vivienda", "Suministros", "Supermercado", "Restaurantes",
            "Transporte", "Salud", "Ocio", "Ropa", "Suscripciones", "Educación", "Regalos", "Otros");

    private static final List<String> ITALIAN = List.of("Casa", "Utenze", "Spesa", "Ristoranti", "Trasporti",
            "Salute", "Svago", "Abbigliamento", "Abbonamenti", "Istruzione", "Regali", "Altro");

    // The category an ingested expense lands in. Kept apart from SPANISH/ITALIAN, whose indexes pair translations.
    private static final String UNCATEGORIZED_SPANISH = "Sin categoría";
    private static final String UNCATEGORIZED_ITALIAN = "Senza categoria";

    private DefaultCategories() {
    }

    /** The name of the "uncategorized" category in {@code locale}'s language (Spanish when unknown). */
    public static String uncategorizedFor(Locale locale) {
        return locale != null && "it".equals(locale.getLanguage()) ? UNCATEGORIZED_ITALIAN : UNCATEGORIZED_SPANISH;
    }

    /** Both names of the "uncategorized" category, {@code locale}'s language first. */
    public static List<String> uncategorizedNames(Locale locale) {
        return uncategorizedFor(locale).equals(UNCATEGORIZED_ITALIAN)
                ? List.of(UNCATEGORIZED_ITALIAN, UNCATEGORIZED_SPANISH)
                : List.of(UNCATEGORIZED_SPANISH, UNCATEGORIZED_ITALIAN);
    }

    /** The default category names for an account in {@code locale}, in display order. */
    public static List<String> namesFor(Locale locale) {
        return locale != null && "it".equals(locale.getLanguage()) ? ITALIAN : SPANISH;
    }

    /**
     * The default category names of the other language than {@code locale}'s, in the same order as
     * {@link #namesFor}: the name at an index translates the name at the same index of the other list.
     */
    static List<String> otherNamesFor(Locale locale) {
        return namesFor(locale) == ITALIAN ? SPANISH : ITALIAN;
    }

    /**
     * A default category with its normalized key and colour slot, for writers that bypass JPA (the bootstrap).
     * The slots are 1..12 in order, which is what least-used assignment gives an account without categories.
     */
    public record Seed(String displayName, String normalizedKey, int colorSlot) {
    }

    public static List<Seed> seedsFor(Locale locale) {
        List<String> names = namesFor(locale);
        return java.util.stream.IntStream.range(0, names.size())
                .mapToObj(i -> new Seed(names.get(i), CategoryNormalizer.normalize(names.get(i)),
                        i % CategoryColors.SLOTS + 1))
                .toList();
    }
}
