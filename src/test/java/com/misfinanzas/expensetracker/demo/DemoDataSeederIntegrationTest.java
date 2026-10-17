package com.misfinanzas.expensetracker.demo;

import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.domain.Transaction;
import com.misfinanzas.expensetracker.domain.CategoryBudget;
import com.misfinanzas.expensetracker.repository.CategoryBudgetRepository;
import com.misfinanzas.expensetracker.repository.CategoryRepository;
import com.misfinanzas.expensetracker.repository.TransactionRepository;
import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.config.UserBootstrap;
import com.misfinanzas.expensetracker.support.PinnedClockConfig;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.context.annotation.Import;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Boots the real context under the {@code demo} profile, but on an in-memory
 * database (the property below beats application-demo.yml) so neither the
 * demo file nor the real expenses file is touched.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:DemoDataSeederIntegrationTest;DB_CLOSE_DELAY=-1"})
@ActiveProfiles("demo")
@Import(PinnedClockConfig.class)
class DemoDataSeederIntegrationTest {

    @Autowired
    private DemoDataSeeder seeder;

    @Autowired
    private TransactionRepository transactionRepository;

    @Autowired
    private CategoryRepository categoryRepository;

    @Autowired
    private CategoryBudgetRepository budgetRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private JdbcTemplate jdbc;

    private long demoUserId() {
        return userRepository.findByEmail(UserBootstrap.DEMO_EMAIL).orElseThrow().getId();
    }

    private List<Transaction> seededTransactions() {
        return transactionRepository.findByUserIdAndDateBetweenOrderByDateDescIdDesc(demoUserId(),
                LocalDate.of(2000, 1, 1), LocalDate.of(2100, 1, 1));
    }

    @Test
    void everySeededRowIsOwnedByTheDemoUser() {
        long demo = demoUserId();

        assertThat(seededTransactions()).isNotEmpty();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM transactions WHERE user_id <> ?", Integer.class, demo))
                .isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM categories WHERE user_id <> ?", Integer.class, demo))
                .isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM category_budgets WHERE user_id <> ?", Integer.class,
                demo)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM categories WHERE user_id = ?", Integer.class, demo))
                .isPositive();
    }

    @Test
    void seedsTwelveMonthsAndBudgets_isIdempotent_andMergesCategoryVariants() {
        List<Transaction> seeded = seededTransactions();

        Set<YearMonth> months = seeded.stream().map(tx -> YearMonth.from(tx.getDate())).collect(Collectors.toSet());
        assertThat(months).hasSize(DemoDataSeeder.MONTHS).contains(PinnedClockConfig.CURRENT_MONTH);
        assertThat(seeded).extracting(Transaction::getCurrency).contains("EUR", "USD");

        // A full past month carries salary, rent and 25-45 expenses (+ trip extras).
        YearMonth lastMonth = PinnedClockConfig.CURRENT_MONTH.minusMonths(1);
        long lastMonthExpenses = seeded.stream()
                .filter(tx -> YearMonth.from(tx.getDate()).equals(lastMonth))
                .filter(tx -> tx.getType().name().equals("EXPENSE"))
                .count();
        assertThat(lastMonthExpenses).isBetween(25L, 50L);

        assertThat(seeder.variantUses()).as("rows saved under a spelling variant").isPositive();

        assertThat(budgetRepository.findAllOrdered(demoUserId())).hasSize(3);

        seeder.run(new DefaultApplicationArguments());
        assertThat(transactionRepository.countByUserId(demoUserId())).isEqualTo(seeded.size());
        assertThat(budgetRepository.findAllOrdered(demoUserId())).hasSize(3)
                .allSatisfy(b -> assertThat(b.getCurrency()).isEqualTo("EUR"))
                .allSatisfy(b -> assertThat(b.getEffectiveFrom())
                        .as("the demo budgets apply to every month").isEqualTo(CategoryBudget.FROM_THE_BEGINNING))
                .extracting(b -> b.getCategory().getNormalizedKey())
                .containsExactlyInAnyOrderElementsOf(DemoDataSeeder.BUDGETS.keySet());

        Map<String, String> categoriesByKey = categoryRepository.findByUserIdOrderByDisplayNameAsc(demoUserId()).stream()
                .collect(Collectors.toMap(Category::getNormalizedKey, Category::getDisplayName));
        assertThat(categoriesByKey).hasSize(9)
                .containsEntry("supermercado", "Supermercado")
                .containsEntry("restaurantes", "Restaurantes")
                .containsKeys("transporte", "vivienda", "suministros", "ocio", "salud", "ropa", "suscripciones");
        assertThat(categoriesByKey.values()).doesNotContainAnyElementsOf(DemoDataSeeder.CATEGORY_VARIANTS);
    }
}
