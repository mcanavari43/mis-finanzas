package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.repository.CategoryRepository;

import java.text.Normalizer;
import java.util.Locale;

/**
 * Resolves a free-form category name suggested at extraction/entry time to
 * an existing {@link Category} when one shares the same normalized
 * identity, or creates a new one otherwise.
 *
 * <p>Per design ("Category Normalization"), semantic near-duplicates
 * (e.g. "Super" vs "Supermercado") are resolved earlier, at extraction time,
 * by asking the vision provider to reuse a fitting existing category name
 * (see {@code ReceiptExtractor#extract}). This class only performs the
 * conservative save-time guard: an exact match on the case/accent/
 * whitespace-insensitive {@code normalizedKey}. It intentionally does not
 * apply fuzzy similarity matching (e.g. Levenshtein) — that remains an open,
 * optional addition per the design, not implemented in this PR.
 */
public class CategoryNormalizer {

    private final CategoryRepository categoryRepository;

    public CategoryNormalizer(CategoryRepository categoryRepository) {
        this.categoryRepository = categoryRepository;
    }

    /**
     * Resolves {@code suggestedName} to an existing category sharing the
     * same normalized key, silently reusing it with no user prompt. When no
     * match exists, persists and returns a new category with
     * {@code suggestedName} as its display name.
     */
    public Category resolve(String suggestedName) {
        String key = normalize(suggestedName);
        return categoryRepository.findByNormalizedKey(key)
                .orElseGet(() -> categoryRepository.save(new Category(suggestedName, key)));
    }

    /**
     * Computes the normalized identity of a category name: lowercase, trim,
     * collapse internal whitespace, and strip diacritics.
     */
    static String normalize(String raw) {
        String lowerTrimmed = raw.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
        String decomposed = Normalizer.normalize(lowerTrimmed, Normalizer.Form.NFD);
        return decomposed.replaceAll("\\p{M}", "");
    }
}
