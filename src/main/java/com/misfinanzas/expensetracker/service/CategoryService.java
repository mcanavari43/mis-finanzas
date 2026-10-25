package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.domain.CategoryKind;
import com.misfinanzas.expensetracker.domain.CategoryBudget;
import com.misfinanzas.expensetracker.repository.CategoryBudgetRepository;
import com.misfinanzas.expensetracker.repository.CategoryRepository;
import com.misfinanzas.expensetracker.repository.TransactionRepository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.YearMonth;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The Categories page: the user's categories with their usage, and the changes the user can make to them.
 * Every method takes the owner's {@code userId}; a category id that is not the user's is a
 * {@link NoSuchElementException} (404), exactly like a missing one, and is checked before anything is written.
 * Rule violations the user can fix are a {@link CategoryRejectedException}.
 */
public class CategoryService {

    static final int MAX_NAME_LENGTH = 255;

    private final CategoryRepository categories;
    private final CategoryNormalizer normalizer;
    private final TransactionRepository transactions;
    private final CategoryBudgetRepository budgets;
    private final TransactionTemplate transaction;
    private final Clock clock;

    public CategoryService(CategoryRepository categories, CategoryNormalizer normalizer,
                           TransactionRepository transactions, CategoryBudgetRepository budgets,
                           PlatformTransactionManager transactionManager, Clock clock) {
        this.categories = categories;
        this.normalizer = normalizer;
        this.transactions = transactions;
        this.budgets = budgets;
        this.transaction = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    /** One row of the page: a category, how many transactions use it, and whether it has a budget this month. */
    public record CategoryOverview(Category category, long transactionCount, boolean hasBudget) {
    }

    /** The user's categories, alphabetical, with their transaction counts and budget presence. */
    public List<CategoryOverview> overview(long userId) {
        Map<Long, Long> counts = transactions.countPerCategory(userId).stream()
                .collect(Collectors.toMap(TransactionRepository.CategoryCount::getCategoryId,
                        TransactionRepository.CategoryCount::getCount));
        // One query for every currency; the version in force is picked per currency, tombstones do not count.
        Set<Long> budgeted = new HashSet<>();
        budgets.findStartedBy(userId, YearMonth.now(clock).atDay(1)).stream()
                .collect(Collectors.groupingBy(CategoryBudget::getCurrency))
                .values().forEach(versions -> BudgetVersions.inForce(versions).values().stream()
                        .filter(version -> !version.isTombstone())
                        .forEach(version -> budgeted.add(version.getCategory().getId())));
        return categories.findByUserIdOrderByDisplayNameAsc(userId).stream()
                .map(category -> new CategoryOverview(category, counts.getOrDefault(category.getId(), 0L),
                        budgeted.contains(category.getId())))
                .toList();
    }

    /** Creates a category; a name that normalizes to an existing category is refused, naming that category. */
    public Category create(long userId, String name) {
        String trimmed = validName(name);
        normalizer.existing(userId, trimmed).ifPresent(existing -> {
            throw new CategoryRejectedException("categories.create.duplicate", existing.getDisplayName());
        });
        return normalizer.resolve(userId, trimmed);
    }

    /**
     * Renames a category (case or accent-only changes included). A name that normalizes to another of the
     * user's categories is refused: merging is the way to join two categories.
     */
    public Category rename(long userId, Long id, String name) {
        Category category = normalizer.find(userId, id);
        String trimmed = validName(name);
        String key = CategoryNormalizer.normalize(trimmed);
        normalizer.existing(userId, trimmed)
                .filter(other -> !other.getId().equals(category.getId()))
                .ifPresent(other -> {
                    throw new CategoryRejectedException("categories.rename.conflict", other.getDisplayName());
                });
        category.setDisplayName(trimmed);
        category.setNormalizedKey(key);
        return categories.save(category);
    }

    /**
     * Merges {@code sourceId} into {@code targetId}, in one transaction: every transaction moves to the target;
     * per currency, all the budget versions (see {@link BudgetService}) of the source move to the target unless
     * the target already has a budget in that currency, meaning at least one version with a limit: then the
     * target's versions are kept and the source's dropped. A target that has only "no budget" versions
     * (tombstones) in a currency has no budget there: its tombstones are deleted and the source's versions
     * move; then the source is deleted. The target keeps its colour. Returns the target.
     */
    public Category merge(long userId, Long sourceId, Long targetId) {
        if (targetId == null) {
            throw new CategoryRejectedException("categories.merge.targetRequired", null);
        }
        Category source = normalizer.find(userId, sourceId);
        Category target = normalizer.find(userId, targetId);
        if (source.getId().equals(target.getId())) {
            throw new CategoryRejectedException("categories.merge.same", source.getDisplayName());
        }
        transaction.executeWithoutResult(status -> {
            // A currency counts as budgeted in the target only when it has a version with a limit.
            Set<String> targetCurrencies = new HashSet<>();
            Set<String> targetOnlyTombstones = new HashSet<>();
            for (CategoryBudget version : budgets.findByUserIdAndCategoryId(userId, target.getId())) {
                if (version.isTombstone()) {
                    targetOnlyTombstones.add(version.getCurrency());
                } else {
                    targetCurrencies.add(version.getCurrency());
                }
            }
            targetOnlyTombstones.removeAll(targetCurrencies);
            for (CategoryBudget budget : budgets.findByUserIdAndCategoryId(userId, source.getId())) {
                String currency = budget.getCurrency();
                if (targetCurrencies.contains(currency)) {
                    budgets.delete(budget);
                } else {
                    if (targetOnlyTombstones.remove(currency)) {
                        // Executes at once (after flushing), so a moved version cannot meet a tombstone of
                        // the same month on the unique key.
                        budgets.deleteTombstones(userId, target.getId(), currency);
                    }
                    budget.setCategory(target);
                    budgets.save(budget);
                }
            }
            transactions.moveToCategory(userId, source, target);
            categories.deleteByIdAndUserId(source.getId(), userId);
        });
        return target;
    }

    /**
     * Adds the default categories of {@code locale} (see {@link DefaultCategories}) that the user does not have
     * yet, in one transaction. A default counts as present when one of the user's categories shares its
     * normalized key, so "supermercado " or "SUPERMERCADO" is not duplicated. Each new category gets the
     * user's least-used colour, like any other new category. Returns how many were added. Used by
     * {@link #seedDefaultsIfEmpty}.
     */
    int addMissingDefaults(long userId, Locale locale) {
        Integer added = transaction.execute(status -> {
            int count = 0;
            for (String name : DefaultCategories.namesFor(locale)) {
                if (normalizer.existing(userId, name).isEmpty()) {
                    normalizer.resolve(userId, name);
                    count++;
                }
            }
            return count;
        });
        return added == null ? 0 : added;
    }

    /**
     * Gives an account without a single category the default ones of {@code locale}; an account with at least
     * one category is never changed. Cheap when there is nothing to do (one count query). Returns how many
     * categories were added.
     */
    public int seedDefaultsIfEmpty(long userId, Locale locale) {
        if (categories.countByUserId(userId) > 0) {
            return 0;
        }
        return addMissingDefaults(userId, locale);
    }

    /**
     * Translates the user's default categories into the language of {@code locale}, in one transaction: a
     * category whose name normalizes to a default of the other language gets the default at the same position
     * of {@code locale}'s set (see {@link DefaultCategories}). Only the name changes; the id, colour, transactions
     * and budgets stay. Renamed and custom categories never match, and a default whose translation the user
     * already has is left as it is. Returns how many categories were renamed. Used when the user switches the
     * UI language.
     */
    public int translateDefaults(long userId, Locale locale) {
        List<String> from = DefaultCategories.otherNamesFor(locale);
        List<String> to = DefaultCategories.namesFor(locale);
        Integer renamed = transaction.execute(status -> {
            int count = 0;
            for (int i = 0; i < from.size(); i++) {
                String target = to.get(i);
                Category category = normalizer.existing(userId, from.get(i)).orElse(null);
                if (category != null && normalizer.existing(userId, target).isEmpty()) {
                    category.setDisplayName(target);
                    category.setNormalizedKey(CategoryNormalizer.normalize(target));
                    categories.save(category);
                    count++;
                }
            }
            return count;
        });
        return renamed == null ? 0 : renamed;
    }

    /** Gives the category another of the twelve colour slots. */
    public Category setColor(long userId, Long id, Integer slot) {
        Category category = normalizer.find(userId, id);
        if (!CategoryColors.isValid(slot)) {
            throw new CategoryRejectedException("categories.color.invalid", category.getDisplayName());
        }
        category.setColorSlot(slot);
        return categories.save(category);
    }

    /** Marks the category as a fixed or a variable expense. */
    public Category setKind(long userId, Long id, CategoryKind kind) {
        Category category = normalizer.find(userId, id);
        if (kind == null) {
            throw new CategoryRejectedException("categories.kind.invalid", category.getDisplayName());
        }
        category.setKind(kind);
        return categories.save(category);
    }

    /** Deletes a category without transactions, with its budgets; one in use is refused (merge it instead). */
    public void delete(long userId, Long id) {
        Category category = normalizer.find(userId, id);
        if (transactions.countByUserIdAndCategoryId(userId, category.getId()) > 0) {
            throw new CategoryRejectedException("categories.delete.inUse", category.getDisplayName());
        }
        transaction.executeWithoutResult(status -> {
            budgets.findByUserIdAndCategoryId(userId, category.getId()).forEach(budgets::delete);
            categories.deleteByIdAndUserId(category.getId(), userId);
        });
    }

    private static String validName(String name) {
        if (name == null || name.isBlank()) {
            throw new CategoryRejectedException("categories.name.required", null);
        }
        String trimmed = name.trim();
        if (trimmed.length() > MAX_NAME_LENGTH) {
            throw new CategoryRejectedException("categories.name.tooLong", null);
        }
        return trimmed;
    }
}
