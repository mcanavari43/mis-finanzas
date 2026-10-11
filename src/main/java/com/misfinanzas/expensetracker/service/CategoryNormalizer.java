package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.repository.CategoryRepository;

import java.text.Normalizer;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.NoSuchElementException;
import java.util.Optional;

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
     * Resolves {@code suggestedName} to one of the user's categories sharing
     * the same normalized key, silently reusing it with no user prompt. When
     * the user has no such category, persists and returns a new one owned by
     * them with {@code suggestedName} as its display name and the user's least-used
     * colour slot (see {@link CategoryColors#leastUsed}). Categories are
     * unique per user: another user's "Supermercado" is never reused.
     */
    public Category resolve(long userId, String suggestedName) {
        String key = normalize(suggestedName);
        return categoryRepository.findByUserIdAndNormalizedKey(userId, key)
                .orElseGet(() -> categoryRepository.save(
                        new Category(userId, suggestedName.trim(), key, nextColorSlot(userId))));
    }

    private int nextColorSlot(long userId) {
        Map<Integer, Long> usage = new HashMap<>();
        categoryRepository.countColorSlots(userId)
                .forEach(row -> usage.put(row.getSlot(), row.getCount()));
        return CategoryColors.leastUsed(usage);
    }

    /**
     * Gives a new account the default categories of its language (see {@link DefaultCategories}).
     * Goes through {@link #resolve}, so a name the account already has is reused, not duplicated.
     */
    public void seedDefaults(long userId, Locale locale) {
        DefaultCategories.namesFor(locale).forEach(name -> resolve(userId, name));
    }

    /** One of the user's categories; an unknown id and another user's id are both a {@link NoSuchElementException}. */
    public Category find(long userId, Long id) {
        return categoryRepository.findByIdAndUserId(id, userId)
                .orElseThrow(() -> new NoSuchElementException("Category not found: " + id));
    }

    /** The user's category sharing {@code name}'s normalized key, if any. Never creates one. */
    public Optional<Category> existing(long userId, String name) {
        if (name == null || name.isBlank()) {
            return Optional.empty();
        }
        return categoryRepository.findByUserIdAndNormalizedKey(userId, normalize(name));
    }

    /** The user's categories, alphabetical. */
    public List<Category> categories(long userId) {
        return categoryRepository.findByUserIdOrderByDisplayNameAsc(userId);
    }

    /** The user's category display names, alphabetical. */
    public List<String> names(long userId) {
        return categoryRepository.findByUserIdOrderByDisplayNameAsc(userId).stream()
                .map(Category::getDisplayName)
                .toList();
    }

    // Spanish "n with tilde" (U+00F1) is a distinct letter, not an accented
    // "n" — it must survive diacritic stripping. It is swapped out for a
    // Private Use Area placeholder (U+E000, never produced by normal input)
    // before NFD decomposition — which would otherwise split it into
    // "n" + combining tilde (U+0303) and strip the mark — and restored
    // afterward. Unicode escapes are used (rather than literal characters)
    // so behavior does not depend on source file encoding.
    private static final String N_TILDE = "ñ";
    private static final String N_TILDE_PLACEHOLDER = "";

    /**
     * Computes the normalized identity of a category name: lowercase, trim,
     * collapse internal whitespace, and strip diacritics — while preserving
     * "n with tilde" (U+00F1) as a distinct letter (see {@link #N_TILDE}).
     */
    static String normalize(String raw) {
        String lowerTrimmed = raw.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
        String protectedNTilde = lowerTrimmed.replace(N_TILDE, N_TILDE_PLACEHOLDER);
        String decomposed = Normalizer.normalize(protectedNTilde, Normalizer.Form.NFD);
        String stripped = decomposed.replaceAll("\\p{M}", "");
        return stripped.replace(N_TILDE_PLACEHOLDER, N_TILDE);
    }
}
