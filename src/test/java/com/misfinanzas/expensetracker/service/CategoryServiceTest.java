package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.domain.CategoryBudget;
import com.misfinanzas.expensetracker.domain.CategoryKind;
import com.misfinanzas.expensetracker.domain.Transaction;
import com.misfinanzas.expensetracker.domain.TransactionType;
import com.misfinanzas.expensetracker.repository.CategoryBudgetRepository;
import com.misfinanzas.expensetracker.repository.CategoryRepository;
import com.misfinanzas.expensetracker.repository.TransactionRepository;
import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.support.Owners;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The rules of the Categories page against the real schema (composite foreign keys included):
 * create, rename, merge and delete, always inside one user's data.
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:CategoryServiceTest;DB_CLOSE_DELAY=-1")
@Transactional
class CategoryServiceTest {

    @Autowired
    private CategoryService service;

    @Autowired
    private UserRepository users;

    @Autowired
    private CategoryRepository categories;

    @Autowired
    private TransactionRepository transactions;

    @Autowired
    private CategoryBudgetRepository budgets;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private JdbcTemplate jdbc;

    private long user;
    private long other;

    @BeforeEach
    void createUsers() {
        user = Owners.create(users, "categories-user@example.com");
        other = Owners.create(users, "categories-other@example.com");
    }

    private Category category(long owner, String name) {
        return categories.save(new Category(owner, name, CategoryNormalizer.normalize(name)));
    }

    private void expense(long owner, Category category, String amount) {
        transactions.save(new Transaction(owner, TransactionType.EXPENSE, new BigDecimal(amount), "EUR",
                LocalDate.of(2026, 6, 10), "Purchase", category));
    }

    private CategoryBudget budget(long owner, Category category, String currency, String limit) {
        return budget(owner, category, currency, CategoryBudget.FROM_THE_BEGINNING, limit);
    }

    private CategoryBudget budget(long owner, Category category, String currency, LocalDate from, String limit) {
        return budgets.save(new CategoryBudget(owner, category, currency, from,
                limit == null ? null : new BigDecimal(limit)));
    }

    private void flush() {
        entityManager.flush();
        entityManager.clear();
    }

    private CategoryRejectedException rejection(Runnable action) {
        try {
            action.run();
        } catch (CategoryRejectedException e) {
            return e;
        }
        throw new AssertionError("Expected the change to be rejected");
    }

    private List<Map<String, Object>> rowsOf(long owner) {
        flush();
        List<Map<String, Object>> rows = new java.util.ArrayList<>();
        rows.addAll(jdbc.queryForList("SELECT * FROM categories WHERE user_id = ? ORDER BY id", owner));
        rows.addAll(jdbc.queryForList("SELECT * FROM transactions WHERE user_id = ? ORDER BY id", owner));
        rows.addAll(jdbc.queryForList("SELECT * FROM category_budgets WHERE user_id = ? ORDER BY id", owner));
        return rows;
    }

    // ---- overview -------------------------------------------------------------------------

    @Test
    void theOverviewCountsOnlyABudgetInForceThisMonth() {
        LocalDate thisMonth = java.time.YearMonth.now().atDay(1);
        Category withTombstone = category(user, "ATombstone");
        Category startsNextYear = category(user, "BFuture");
        Category replaced = category(user, "CReplaced");
        budget(user, withTombstone, "EUR", "50.00");
        budget(user, withTombstone, "EUR", thisMonth, null);
        budget(user, startsNextYear, "EUR", thisMonth.plusYears(1), "50.00");
        budget(user, replaced, "EUR", "50.00");
        budget(user, replaced, "EUR", thisMonth.minusMonths(1), "70.00");
        flush();

        assertThat(service.overview(user)).extracting(row -> row.category().getDisplayName(),
                        CategoryService.CategoryOverview::hasBudget)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("ATombstone", false),
                        org.assertj.core.groups.Tuple.tuple("BFuture", false),
                        org.assertj.core.groups.Tuple.tuple("CReplaced", true));
    }

    @Test
    void theOverviewListsTheUsersCategoriesWithTransactionCountsAndBudgets() {
        Category ocio = category(user, "Ocio");
        Category ropa = category(user, "Ropa");
        Category vivienda = category(user, "Vivienda");
        expense(user, ocio, "10.00");
        expense(user, ocio, "5.00");
        expense(user, vivienda, "700.00");
        budget(user, ropa, "EUR", "50.00");
        category(other, "Ajeno");
        flush();

        List<CategoryService.CategoryOverview> overview = service.overview(user);

        assertThat(overview).extracting(row -> row.category().getDisplayName(), CategoryService.CategoryOverview::transactionCount,
                        CategoryService.CategoryOverview::hasBudget)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("Ocio", 2L, false),
                        org.assertj.core.groups.Tuple.tuple("Ropa", 0L, true),
                        org.assertj.core.groups.Tuple.tuple("Vivienda", 1L, false));
    }

    // ---- create ---------------------------------------------------------------------------

    @Test
    void createAddsACategoryWithATrimmedName() {
        Category created = service.create(user, "  Mascotas ");

        assertThat(created.getDisplayName()).isEqualTo("Mascotas");
        assertThat(created.getNormalizedKey()).isEqualTo("mascotas");
        assertThat(created.getUserId()).isEqualTo(user);
    }

    @Test
    void createRefusesANearDuplicateAndNamesTheExistingCategory() {
        category(user, "Educación");

        CategoryRejectedException rejected = rejection(() -> service.create(user, "EDUCACION"));

        assertThat(rejected.getMessageKey()).isEqualTo("categories.create.duplicate");
        assertThat(rejected.getArgument()).isEqualTo("Educación");
        assertThat(categories.findByUserIdOrderByDisplayNameAsc(user)).hasSize(1);
    }

    @Test
    void anotherUsersCategoryIsNoDuplicate() {
        category(other, "Mascotas");

        assertThat(service.create(user, "Mascotas").getUserId()).isEqualTo(user);
    }

    @Test
    void createRefusesABlankOrTooLongName() {
        assertThat(rejection(() -> service.create(user, "   ")).getMessageKey()).isEqualTo("categories.name.required");
        assertThat(rejection(() -> service.create(user, null)).getMessageKey()).isEqualTo("categories.name.required");
        assertThat(rejection(() -> service.create(user, "x".repeat(256))).getMessageKey())
                .isEqualTo("categories.name.tooLong");
    }

    // ---- rename ---------------------------------------------------------------------------

    @Test
    void renameChangesTheNameAndItsNormalizedKey() {
        Category ocio = category(user, "Ocio");

        service.rename(user, ocio.getId(), "Tiempo libre");
        flush();

        Category renamed = categories.findByIdAndUserId(ocio.getId(), user).orElseThrow();
        assertThat(renamed.getDisplayName()).isEqualTo("Tiempo libre");
        assertThat(renamed.getNormalizedKey()).isEqualTo("tiempo libre");
    }

    @Test
    void renameMayChangeOnlyCaseOrAccents() {
        Category ocio = category(user, "ocio");

        service.rename(user, ocio.getId(), "Ócio");

        assertThat(categories.findByIdAndUserId(ocio.getId(), user).orElseThrow().getDisplayName()).isEqualTo("Ócio");
    }

    @Test
    void renameOntoAnotherCategorysNameIsRefusedSuggestingAMerge() {
        Category ocio = category(user, "Ocio");
        category(user, "Restaurantes");

        CategoryRejectedException rejected = rejection(() -> service.rename(user, ocio.getId(), "restaurantes"));

        assertThat(rejected.getMessageKey()).isEqualTo("categories.rename.conflict");
        assertThat(rejected.getArgument()).isEqualTo("Restaurantes");
        flush();
        assertThat(categories.findByIdAndUserId(ocio.getId(), user).orElseThrow().getDisplayName()).isEqualTo("Ocio");
    }

    @Test
    void renamingAnotherUsersCategoryIsNotFound() {
        Category theirs = category(other, "Ajeno");

        assertThatThrownBy(() -> service.rename(user, theirs.getId(), "Mio")).isInstanceOf(NoSuchElementException.class);
        assertThatThrownBy(() -> service.rename(user, 999_999L, "Mio")).isInstanceOf(NoSuchElementException.class);
    }

    // ---- merge ----------------------------------------------------------------------------

    @Test
    void mergeMovesEveryTransactionToTheTargetAndDeletesTheSource() {
        Category bares = category(user, "Bares");
        Category restaurantes = category(user, "Restaurantes");
        expense(user, bares, "10.00");
        expense(user, bares, "12.00");
        expense(user, restaurantes, "30.00");

        service.merge(user, bares.getId(), restaurantes.getId());
        flush();

        assertThat(categories.findByIdAndUserId(bares.getId(), user)).isEmpty();
        assertThat(Owners.transactionsOf(transactions, user))
                .allSatisfy(tx -> assertThat(tx.getCategory().getId()).isEqualTo(restaurantes.getId()))
                .hasSize(3);
    }

    @Test
    void mergeMovesTheSourceBudgetWhenOnlyTheSourceHasOne() {
        Category bares = category(user, "Bares");
        Category restaurantes = category(user, "Restaurantes");
        CategoryBudget sourceBudget = budget(user, bares, "EUR", "80.00");

        service.merge(user, bares.getId(), restaurantes.getId());
        flush();

        CategoryBudget moved = budgets.findByIdAndUserId(sourceBudget.getId(), user).orElseThrow();
        assertThat(moved.getCategory().getId()).isEqualTo(restaurantes.getId());
        assertThat(moved.getMonthlyLimit()).isEqualByComparingTo("80.00");
    }

    @Test
    void mergeMovesEveryVersionOfTheSourceBudgetWhenOnlyTheSourceHasOne() {
        Category bares = category(user, "Bares");
        Category restaurantes = category(user, "Restaurantes");
        budget(user, bares, "EUR", "80.00");
        budget(user, bares, "EUR", LocalDate.of(2026, 11, 1), "90.00");
        budget(user, bares, "EUR", LocalDate.of(2027, 1, 1), null);

        service.merge(user, bares.getId(), restaurantes.getId());
        flush();

        assertThat(budgets.findAllOrdered(user)).extracting(b -> b.getCategory().getId(),
                        CategoryBudget::getEffectiveFrom, CategoryBudget::getMonthlyLimit)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(restaurantes.getId(), CategoryBudget.FROM_THE_BEGINNING,
                                new BigDecimal("80.00")),
                        org.assertj.core.groups.Tuple.tuple(restaurantes.getId(), LocalDate.of(2026, 11, 1),
                                new BigDecimal("90.00")),
                        org.assertj.core.groups.Tuple.tuple(restaurantes.getId(), LocalDate.of(2027, 1, 1), null));
    }

    @Test
    void mergeTreatsATargetWithOnlyTombstonesInACurrencyAsHavingNoBudgetThere() {
        Category bares = category(user, "Bares");
        Category restaurantes = category(user, "Restaurantes");
        budget(user, bares, "EUR", "80.00");
        budget(user, bares, "EUR", LocalDate.of(2026, 11, 1), "90.00");
        // Same month as a source version: it would collide on the unique key if it were kept.
        budget(user, restaurantes, "EUR", LocalDate.of(2026, 11, 1), null);
        budget(user, restaurantes, "EUR", LocalDate.of(2027, 2, 1), null);

        service.merge(user, bares.getId(), restaurantes.getId());
        flush();

        assertThat(budgets.findAllOrdered(user)).extracting(b -> b.getCategory().getId(),
                        CategoryBudget::getEffectiveFrom, CategoryBudget::getMonthlyLimit)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(restaurantes.getId(), CategoryBudget.FROM_THE_BEGINNING,
                                new BigDecimal("80.00")),
                        org.assertj.core.groups.Tuple.tuple(restaurantes.getId(), LocalDate.of(2026, 11, 1),
                                new BigDecimal("90.00")));
    }

    @Test
    void mergeKeepsATargetThatHasALimitInTheCurrencyEvenIfItAlsoHasTombstones() {
        Category bares = category(user, "Bares");
        Category restaurantes = category(user, "Restaurantes");
        budget(user, bares, "EUR", "80.00");
        budget(user, restaurantes, "EUR", "200.00");
        budget(user, restaurantes, "EUR", LocalDate.of(2027, 2, 1), null);

        service.merge(user, bares.getId(), restaurantes.getId());
        flush();

        assertThat(budgets.findAllOrdered(user)).extracting(CategoryBudget::getEffectiveFrom,
                        CategoryBudget::getMonthlyLimit)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(CategoryBudget.FROM_THE_BEGINNING, new BigDecimal("200.00")),
                        org.assertj.core.groups.Tuple.tuple(LocalDate.of(2027, 2, 1), null));
    }

    @Test
    void mergeDropsEveryVersionOfTheSourceCurrencyWhenTheTargetHasBudgetsThere() {
        Category bares = category(user, "Bares");
        Category restaurantes = category(user, "Restaurantes");
        budget(user, bares, "EUR", "80.00");
        budget(user, bares, "EUR", LocalDate.of(2026, 11, 1), "90.00");
        budget(user, restaurantes, "EUR", LocalDate.of(2026, 5, 1), "200.00");

        service.merge(user, bares.getId(), restaurantes.getId());
        flush();

        assertThat(budgets.findAllOrdered(user)).singleElement().satisfies(left -> {
            assertThat(left.getCategory().getId()).isEqualTo(restaurantes.getId());
            assertThat(left.getEffectiveFrom()).isEqualTo(LocalDate.of(2026, 5, 1));
        });
    }

    @Test
    void mergeKeepsTheTargetBudgetAndDropsTheSourceBudgetWhenBothHaveOne_perCurrency() {
        Category bares = category(user, "Bares");
        Category restaurantes = category(user, "Restaurantes");
        budget(user, bares, "EUR", "80.00");
        CategoryBudget sourceUsd = budget(user, bares, "USD", "40.00");
        CategoryBudget targetEur = budget(user, restaurantes, "EUR", "200.00");

        service.merge(user, bares.getId(), restaurantes.getId());
        flush();

        List<CategoryBudget> left = budgets.findAllOrdered(user);
        assertThat(left).extracting(CategoryBudget::getCurrency, b -> b.getMonthlyLimit().toPlainString(),
                        b -> b.getCategory().getId())
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("EUR", "200.00", restaurantes.getId()),
                        org.assertj.core.groups.Tuple.tuple("USD", "40.00", restaurantes.getId()));
        assertThat(left).extracting(CategoryBudget::getId).containsExactlyInAnyOrder(targetEur.getId(), sourceUsd.getId());
    }

    @Test
    void mergeIntoItselfIsRefused() {
        Category ocio = category(user, "Ocio");

        assertThat(rejection(() -> service.merge(user, ocio.getId(), ocio.getId())).getMessageKey())
                .isEqualTo("categories.merge.same");
        assertThat(rejection(() -> service.merge(user, ocio.getId(), null)).getMessageKey())
                .isEqualTo("categories.merge.targetRequired");
        assertThat(categories.findByIdAndUserId(ocio.getId(), user)).isPresent();
    }

    @Test
    void mergeWithAnotherUsersCategoryOnEitherSideIsNotFound_andChangesNothing() {
        Category mine = category(user, "Ocio");
        expense(user, mine, "10.00");
        Category theirs = category(other, "Ajeno");
        expense(other, theirs, "20.00");
        List<Map<String, Object>> mineBefore = rowsOf(user);
        List<Map<String, Object>> theirsBefore = rowsOf(other);

        assertThatThrownBy(() -> service.merge(user, mine.getId(), theirs.getId()))
                .isInstanceOf(NoSuchElementException.class);
        assertThatThrownBy(() -> service.merge(user, theirs.getId(), mine.getId()))
                .isInstanceOf(NoSuchElementException.class);

        assertThat(rowsOf(user)).isEqualTo(mineBefore);
        assertThat(rowsOf(other)).isEqualTo(theirsBefore);
    }

    // ---- colour ---------------------------------------------------------------------------

    private Category category(long owner, String name, int slot) {
        return categories.save(new Category(owner, name, CategoryNormalizer.normalize(name), slot));
    }

    @Test
    void aNewCategoryTakesTheLeastUsedColourSlot() {
        category(user, "Uno", 1);
        category(user, "Dos", 2);
        category(user, "Otro uno", 1);
        category(other, "Ajeno", 3);

        assertThat(service.create(user, "Nueva").getColorSlot()).isEqualTo(3);
    }

    @Test
    void theColourCanBeChangedToAnyOfTheTwelveSlots() {
        Category ocio = category(user, "Ocio", 1);

        service.setColor(user, ocio.getId(), 12);
        flush();

        assertThat(categories.findByIdAndUserId(ocio.getId(), user).orElseThrow().getColorSlot()).isEqualTo(12);
    }

    @Test
    void aSlotOutsideOneToTwelveIsRefused() {
        Category ocio = category(user, "Ocio", 5);

        assertThat(rejection(() -> service.setColor(user, ocio.getId(), 13)).getMessageKey())
                .isEqualTo("categories.color.invalid");
        assertThat(rejection(() -> service.setColor(user, ocio.getId(), null)).getMessageKey())
                .isEqualTo("categories.color.invalid");
        flush();
        assertThat(categories.findByIdAndUserId(ocio.getId(), user).orElseThrow().getColorSlot()).isEqualTo(5);
    }

    @Test
    void changingTheColourOfAnotherUsersCategoryIsNotFound() {
        Category theirs = category(other, "Ajeno", 4);

        assertThatThrownBy(() -> service.setColor(user, theirs.getId(), 6)).isInstanceOf(NoSuchElementException.class);
        flush();
        assertThat(categories.findByIdAndUserId(theirs.getId(), other).orElseThrow().getColorSlot()).isEqualTo(4);
    }

    @Test
    void aCategoryStartsVariable_andCanBeMarkedFixed() {
        Category alquiler = service.create(user, "Alquiler");
        assertThat(alquiler.getKind()).isEqualTo(CategoryKind.VARIABLE);

        service.setKind(user, alquiler.getId(), CategoryKind.FIXED);
        flush();

        assertThat(categories.findByIdAndUserId(alquiler.getId(), user).orElseThrow().getKind())
                .isEqualTo(CategoryKind.FIXED);
    }

    @Test
    void aMissingKindIsRefused() {
        Category ocio = category(user, "Ocio", 5);

        assertThat(rejection(() -> service.setKind(user, ocio.getId(), null)).getMessageKey())
                .isEqualTo("categories.kind.invalid");
        flush();
        assertThat(categories.findByIdAndUserId(ocio.getId(), user).orElseThrow().getKind())
                .isEqualTo(CategoryKind.VARIABLE);
    }

    @Test
    void changingTheKindOfAnotherUsersCategoryIsNotFound() {
        Category theirs = category(other, "Ajeno", 4);

        assertThatThrownBy(() -> service.setKind(user, theirs.getId(), CategoryKind.FIXED))
                .isInstanceOf(NoSuchElementException.class);
        flush();
        assertThat(categories.findByIdAndUserId(theirs.getId(), other).orElseThrow().getKind())
                .isEqualTo(CategoryKind.VARIABLE);
    }

    @Test
    void mergeKeepsTheTargetsColour_andRenameKeepsTheColour() {
        Category bares = category(user, "Bares", 2);
        Category restaurantes = category(user, "Restaurantes", 9);

        service.merge(user, bares.getId(), restaurantes.getId());
        service.rename(user, restaurantes.getId(), "Comer fuera");
        flush();

        Category kept = categories.findByIdAndUserId(restaurantes.getId(), user).orElseThrow();
        assertThat(kept.getDisplayName()).isEqualTo("Comer fuera");
        assertThat(kept.getColorSlot()).isEqualTo(9);
    }

    // ---- delete ---------------------------------------------------------------------------

    @Test
    void deleteRemovesAnUnusedCategoryTogetherWithItsBudgets() {
        Category ropa = category(user, "Ropa");
        budget(user, ropa, "EUR", "50.00");
        budget(user, ropa, "USD", "20.00");

        service.delete(user, ropa.getId());
        flush();

        assertThat(categories.findByIdAndUserId(ropa.getId(), user)).isEmpty();
        assertThat(budgets.findAllOrdered(user)).isEmpty();
    }

    @Test
    void deleteIsRefusedWhileTheCategoryHasTransactions_suggestingAMerge() {
        Category ocio = category(user, "Ocio");
        expense(user, ocio, "10.00");
        List<Map<String, Object>> before = rowsOf(user);

        CategoryRejectedException rejected = rejection(() -> service.delete(user, ocio.getId()));

        assertThat(rejected.getMessageKey()).isEqualTo("categories.delete.inUse");
        assertThat(rowsOf(user)).isEqualTo(before);
    }

    @Test
    void deletingAnotherUsersCategoryIsNotFound() {
        Category theirs = category(other, "Ajeno");

        assertThatThrownBy(() -> service.delete(user, theirs.getId())).isInstanceOf(NoSuchElementException.class);
        flush();
        assertThat(categories.findByIdAndUserId(theirs.getId(), other)).isPresent();
    }

    // ---- default categories -----------------------------------------------------------------

    private List<String> namesOf(long owner) {
        flush();
        return categories.findByUserIdOrderByDisplayNameAsc(owner).stream().map(Category::getDisplayName).toList();
    }

    @Test
    void addMissingDefaultsGivesAnAccountWithoutCategoriesTheWholeSetWithTwelveDistinctColours() {
        int added = service.addMissingDefaults(user, Locale.forLanguageTag("es"));
        flush();

        assertThat(added).isEqualTo(12);
        List<Category> seeded = categories.findByUserIdOrderByDisplayNameAsc(user);
        assertThat(seeded).extracting(Category::getDisplayName)
                .containsExactlyInAnyOrderElementsOf(DefaultCategories.namesFor(Locale.forLanguageTag("es")));
        assertThat(seeded).extracting(Category::getColorSlot).doesNotHaveDuplicates()
                .allSatisfy(slot -> assertThat(slot).isBetween(1, 12));
        assertThat(namesOf(other)).isEmpty();
    }

    @Test
    void addMissingDefaultsUsesTheItalianSetForAnItalianLocale() {
        int added = service.addMissingDefaults(user, Locale.ITALIAN);

        assertThat(added).isEqualTo(12);
        assertThat(namesOf(user)).containsExactlyInAnyOrderElementsOf(DefaultCategories.namesFor(Locale.ITALIAN));
    }

    @Test
    void addMissingDefaultsOnlyAddsTheNamesTheAccountDoesNotHaveYet_ignoringCaseAccentsAndSpaces() {
        category(user, "supermercado ");
        category(user, "EDUCACION");
        category(user, "Mascotas");
        flush();

        int added = service.addMissingDefaults(user, Locale.forLanguageTag("es"));

        assertThat(added).isEqualTo(10);
        List<String> names = namesOf(user);
        assertThat(names).hasSize(13).contains("supermercado ", "EDUCACION", "Mascotas", "Vivienda", "Otros")
                .doesNotContain("Supermercado", "Educación");
    }

    @Test
    void addMissingDefaultsAddsNothingWhenEveryDefaultIsAlreadyThere() {
        service.addMissingDefaults(user, Locale.forLanguageTag("es"));
        flush();

        assertThat(service.addMissingDefaults(user, Locale.forLanguageTag("es"))).isZero();
        assertThat(namesOf(user)).hasSize(12);
    }

    @Test
    void addMissingDefaultsGivesTheNewCategoriesTheLeastUsedColours() {
        category(user, "Mascotas", 1);
        category(user, "Viajes", 2);
        flush();

        service.addMissingDefaults(user, Locale.forLanguageTag("es"));
        flush();

        List<Integer> slots = categories.findByUserIdOrderByDisplayNameAsc(user).stream()
                .map(Category::getColorSlot).toList();
        assertThat(slots).hasSize(14);
        assertThat(java.util.Set.copyOf(slots)).as("the ten free colours are used before any repeats").hasSize(12);
        assertThat(slots).allSatisfy(slot -> assertThat(java.util.Collections.frequency(slots, slot)).isLessThanOrEqualTo(2));
    }

    @Test
    void seedDefaultsIfEmptySeedsAnAccountWithoutCategories() {
        assertThat(service.seedDefaultsIfEmpty(user, Locale.ITALIAN)).isEqualTo(12);
        assertThat(namesOf(user)).contains("Spesa", "Altro");
    }

    @Test
    void seedDefaultsIfEmptyNeverTouchesAnAccountThatHasACategory() {
        category(user, "Mascotas");
        flush();

        assertThat(service.seedDefaultsIfEmpty(user, Locale.forLanguageTag("es"))).isZero();
        assertThat(namesOf(user)).containsExactly("Mascotas");
    }

    // ---- language switch ------------------------------------------------------------------

    @Test
    void translateDefaultsRenamesTheSpanishDefaultsToItalianKeepingIdColourAndTransactions() {
        service.addMissingDefaults(user, Locale.forLanguageTag("es"));
        flush();
        Category supermercado = categories.findByUserIdAndNormalizedKey(user, "supermercado").orElseThrow();
        expense(user, supermercado, "42.00");
        flush();

        int renamed = service.translateDefaults(user, Locale.ITALIAN);
        flush();

        assertThat(renamed).isEqualTo(12);
        assertThat(namesOf(user)).containsExactlyInAnyOrderElementsOf(DefaultCategories.namesFor(Locale.ITALIAN));
        Category spesa = categories.findByIdAndUserId(supermercado.getId(), user).orElseThrow();
        assertThat(spesa.getDisplayName()).isEqualTo("Spesa");
        assertThat(spesa.getNormalizedKey()).isEqualTo("spesa");
        assertThat(spesa.getColorSlot()).isEqualTo(supermercado.getColorSlot());
        assertThat(Owners.transactionsOf(transactions, user))
                .singleElement().satisfies(tx -> assertThat(tx.getCategory().getId()).isEqualTo(spesa.getId()));
    }

    @Test
    void translateDefaultsRenamesTheItalianDefaultsToSpanish() {
        service.addMissingDefaults(user, Locale.ITALIAN);
        flush();

        assertThat(service.translateDefaults(user, Locale.forLanguageTag("es"))).isEqualTo(12);
        assertThat(namesOf(user))
                .containsExactlyInAnyOrderElementsOf(DefaultCategories.namesFor(Locale.forLanguageTag("es")));
    }

    @Test
    void translateDefaultsLeavesRenamedAndCustomCategoriesAlone() {
        category(user, "Spesa");
        Category ocio = category(user, "Svago");
        service.rename(user, ocio.getId(), "Tempo libero");
        category(user, "Animali");
        flush();

        assertThat(service.translateDefaults(user, Locale.forLanguageTag("es"))).isEqualTo(1);
        assertThat(namesOf(user)).containsExactly("Animali", "Supermercado", "Tempo libero");
    }

    @Test
    void translateDefaultsSkipsADefaultWhoseTranslationTheUserAlreadyHas() {
        category(user, "Spesa");
        category(user, "supermercado");
        category(user, "Altro");
        flush();

        assertThat(service.translateDefaults(user, Locale.forLanguageTag("es"))).isEqualTo(1);
        assertThat(namesOf(user)).containsExactlyInAnyOrder("Spesa", "supermercado", "Otros");
    }

    @Test
    void translateDefaultsOnlyTouchesTheGivenUsersCategories() {
        category(user, "Spesa");
        category(other, "Spesa");
        flush();

        service.translateDefaults(user, Locale.forLanguageTag("es"));

        assertThat(namesOf(user)).containsExactly("Supermercado");
        assertThat(namesOf(other)).containsExactly("Spesa");
    }

    @Test
    void translateDefaultsChangesNothingWhenTheNamesAreAlreadyInTheNewLanguage() {
        service.addMissingDefaults(user, Locale.ITALIAN);
        flush();

        assertThat(service.translateDefaults(user, Locale.ITALIAN)).isZero();
        assertThat(namesOf(user)).containsExactlyInAnyOrderElementsOf(DefaultCategories.namesFor(Locale.ITALIAN));
    }
}
