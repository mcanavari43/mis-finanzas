package com.misfinanzas.expensetracker.demo;

import com.misfinanzas.expensetracker.config.UserBootstrap;
import com.misfinanzas.expensetracker.domain.CategoryBudget;
import com.misfinanzas.expensetracker.domain.TransactionType;
import com.misfinanzas.expensetracker.repository.CategoryBudgetRepository;
import com.misfinanzas.expensetracker.repository.CategoryRepository;
import com.misfinanzas.expensetracker.repository.TransactionRepository;
import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.service.BudgetService;
import com.misfinanzas.expensetracker.service.TransactionCommand;
import com.misfinanzas.expensetracker.service.TransactionService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.time.Month;
import java.time.YearMonth;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Fills the separate demo database ({@code demo} profile only) with twelve
 * months of fictitious, deterministic income and expenses so the dashboard
 * can be explored across past periods.
 *
 * <p>Everything is owned by the demo user ({@link UserBootstrap#DEMO_EMAIL}),
 * the account every visitor is signed in as. Runs only when that user has no
 * transactions, so restarts never duplicate data. Every row goes through {@link TransactionService} (and so
 * the real {@code CategoryNormalizer}): the occasional category spelled
 * "supermercado" or "Supermercádo" merges into the existing "Supermercado".
 */
@Component
@Profile("demo")
public class DemoDataSeeder implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DemoDataSeeder.class);

    static final long SEED = 20_261_007L;
    static final int MONTHS = 12;
    /** Spelling variants that must merge into an existing category. */
    static final List<String> CATEGORY_VARIANTS = List.of("supermercado", "Supermercádo", "restaurantes ");

    /** The demo budgets apply to every month of the demo year, so the demo insights never lose them. */
    private static final YearMonth FROM_THE_BEGINNING = YearMonth.from(CategoryBudget.FROM_THE_BEGINNING);
    private static final String EUR = "EUR";
    private static final String USD = "USD";

    /** Demo EUR monthly budgets by category normalized key. */
    static final Map<String, BigDecimal> BUDGETS = Map.of(
            "restaurantes", new BigDecimal("200.00"),
            "ocio", new BigDecimal("150.00"),
            "supermercado", new BigDecimal("400.00"));

    private final TransactionService transactionService;
    private final TransactionRepository transactionRepository;
    private final BudgetService budgetService;
    private final CategoryRepository categoryRepository;
    private final CategoryBudgetRepository budgetRepository;
    private final UserRepository userRepository;
    private final TransactionTemplate transactionTemplate;
    private final Clock clock;
    private int variantUses;

    public DemoDataSeeder(TransactionService transactionService, TransactionRepository transactionRepository,
                          BudgetService budgetService, CategoryRepository categoryRepository,
                          CategoryBudgetRepository budgetRepository, UserRepository userRepository,
                          PlatformTransactionManager transactionManager, Clock clock) {
        this.transactionService = transactionService;
        this.transactionRepository = transactionRepository;
        this.budgetService = budgetService;
        this.categoryRepository = categoryRepository;
        this.budgetRepository = budgetRepository;
        this.userRepository = userRepository;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    @Override
    public void run(ApplicationArguments args) {
        long userId = demoUserId();
        long existing = transactionRepository.countByUserId(userId);
        if (existing > 0) {
            log.info("Demo data seeding skipped: the demo user already has {} transactions", existing);
        } else {
            Integer created = transactionTemplate.execute(status -> seed(userId));
            log.info("Demo data seeded: {} fictitious transactions over the last {} months", created, MONTHS);
        }
        // Independent check, so demo databases seeded before budgets existed get them too.
        transactionTemplate.executeWithoutResult(status -> seedBudgets(userId));
    }

    /** The account the demo profile signs every visitor in as; created by the migration strategy. */
    private long demoUserId() {
        return userRepository.findByEmail(UserBootstrap.DEMO_EMAIL)
                .orElseThrow(() -> new IllegalStateException("The demo user does not exist"))
                .getId();
    }

    /**
     * Wipes the demo user's budgets, transactions and categories (nobody
     * else's) and seeds a fresh year ending
     * today (per the injected clock), all in one transaction so visitors never
     * see a half-empty demo. Used by the nightly {@link DemoResetJob}.
     */
    public int reseed() {
        long userId = demoUserId();
        Integer created = transactionTemplate.execute(status -> {
            budgetRepository.deleteAllByUserId(userId);
            transactionRepository.deleteAllByUserId(userId);
            categoryRepository.deleteAllByUserId(userId);
            int rows = seed(userId);
            seedBudgets(userId);
            return rows;
        });
        log.info("Demo data reset: {} fictitious transactions over the last {} months", created, MONTHS);
        return created == null ? 0 : created;
    }

    private void seedBudgets(long userId) {
        if (!budgetService.findAll(userId).isEmpty()) {
            return;
        }
        BUDGETS.forEach((key, limit) -> categoryRepository.findByUserIdAndNormalizedKey(userId, key)
                .ifPresent(category -> budgetService.save(userId, category.getId(), EUR, FROM_THE_BEGINNING, limit)));
        log.info("Demo budgets seeded for {}", BUDGETS.keySet());
    }

    private int seed(long userId) {
        Random random = new Random(SEED);
        LocalDate today = LocalDate.now(clock);
        YearMonth current = YearMonth.from(today);
        int created = 0;
        for (int back = MONTHS - 1; back >= 0; back--) {
            YearMonth month = current.minusMonths(back);
            int lastDay = month.equals(current) ? today.getDayOfMonth() : month.lengthOfMonth();
            boolean variantsAllowed = back < MONTHS - 1; // canonical names are created first
            created += seedMonth(userId, random, month, lastDay, variantsAllowed, back == 4 || back == 3);
        }
        return created;
    }

    private int seedMonth(long userId, Random random, YearMonth month, int lastDay, boolean variantsAllowed, boolean usdTrip) {
        int created = 0;
        // Income: salary early in the month, plus occasional freelance work.
        created += income(userId, month, lastDay, 1 + random.nextInt(3), amount(random, 2_380, 2_460), "Nómina Acme S.L.");
        if (random.nextDouble() < 0.35) {
            created += income(userId, month, lastDay, 10 + random.nextInt(15), amount(random, 300, 950),
                    "Proyecto freelance");
        }

        // Fixed monthly expenses.
        created += expense(userId, month, lastDay, 1, new BigDecimal("850.00"), "Alquiler piso", "Vivienda", EUR);
        created += expense(userId, month, lastDay, 5, amount(random, 38, 95), "Endesa luz", "Suministros", EUR);
        created += expense(userId, month, lastDay, 8, amount(random, 18, 42), "Canal de Isabel II", "Suministros", EUR);
        created += expense(userId, month, lastDay, 12, new BigDecimal("45.00"), "Movistar fibra", "Suministros", EUR);
        created += expense(userId, month, lastDay, 15, new BigDecimal("12.99"), "Netflix", "Suscripciones", EUR);
        created += expense(userId, month, lastDay, 17, new BigDecimal("10.99"), "Spotify", "Suscripciones", EUR);
        created += expense(userId, month, lastDay, 20, new BigDecimal("2.99"), "iCloud", "Suscripciones", EUR);
        int fixed = 7;

        // Variable expenses with seasonality; the current month is pro-rated.
        int target = 25 + random.nextInt(21);
        int variable = Math.max(3, (target - fixed) * lastDay / month.lengthOfMonth());
        Map<String, Double> weights = weights(month.getMonth());
        for (int i = 0; i < variable; i++) {
            String category = pick(random, weights);
            Spend spend = spendFor(random, category);
            String name = category;
            if (variantsAllowed && "Supermercado".equals(category) && random.nextDouble() < 0.15) {
                name = random.nextBoolean() ? CATEGORY_VARIANTS.get(0) : CATEGORY_VARIANTS.get(1);
                variantUses++;
            } else if (variantsAllowed && "Restaurantes".equals(category) && random.nextDouble() < 0.1) {
                name = CATEGORY_VARIANTS.get(2);
                variantUses++;
            }
            created += expense(userId, month, lastDay, 1 + random.nextInt(lastDay), spend.amount(), spend.concept(),
                    name, EUR);
        }

        if (usdTrip) {
            created += expense(userId, month, lastDay, 9, amount(random, 380, 520), "Hotel Manhattan", "Ocio", USD);
            created += expense(userId, month, lastDay, 10, amount(random, 25, 70), "Joe's Pizza", "Restaurantes", USD);
            created += expense(userId, month, lastDay, 11, amount(random, 30, 33), "MTA MetroCard", "Transporte", USD);
            created += expense(userId, month, lastDay, 12, amount(random, 40, 120), "Broadway show", "Ocio", USD);
            created += expense(userId, month, lastDay, 13, amount(random, 60, 140), "Macy's", "Ropa", USD);
        }
        return created;
    }

    /** How many rows were saved under a spelling variant in the last seeding run. */
    int variantUses() {
        return variantUses;
    }

    private static Map<String, Double> weights(Month month) {
        Map<String, Double> weights = new LinkedHashMap<>();
        weights.put("Supermercado", 30.0);
        weights.put("Restaurantes", 14.0);
        weights.put("Transporte", 14.0);
        weights.put("Ocio", 8.0);
        weights.put("Salud", 5.0);
        weights.put("Ropa", 4.0);
        boolean summerOrDecember = month == Month.JUNE || month == Month.JULY || month == Month.AUGUST
                || month == Month.DECEMBER;
        if (summerOrDecember) {
            weights.merge("Ocio", 2.0, (a, b) -> a * b);
            weights.merge("Restaurantes", 1.6, (a, b) -> a * b);
        }
        if (month == Month.JANUARY || month == Month.JULY) {
            weights.merge("Ropa", 3.0, (a, b) -> a * b);
        }
        return weights;
    }

    private static String pick(Random random, Map<String, Double> weights) {
        double total = weights.values().stream().mapToDouble(Double::doubleValue).sum();
        double roll = random.nextDouble() * total;
        for (Map.Entry<String, Double> entry : weights.entrySet()) {
            roll -= entry.getValue();
            if (roll < 0) {
                return entry.getKey();
            }
        }
        return "Supermercado";
    }

    private static Spend spendFor(Random random, String category) {
        return switch (category) {
            case "Supermercado" -> new Spend(oneOf(random, "Mercadona", "Lidl", "Carrefour", "Dia", "Alcampo"),
                    amount(random, 8, 95));
            case "Restaurantes" -> new Spend(oneOf(random, "Bar Manolo", "Telepizza", "VIPS", "Cervecería La Sureña",
                    "Sushi Kyoto", "Café Comercial"), amount(random, 9, 65));
            case "Transporte" -> new Spend(oneOf(random, "Renfe Cercanías", "Metro de Madrid", "Cabify",
                    "Gasolinera Repsol", "BlaBlaCar"), amount(random, 2, 60));
            case "Ocio" -> new Spend(oneOf(random, "Cines Yelmo", "Entradas concierto", "Casa del Libro",
                    "Escape room", "Bolera"), amount(random, 8, 80));
            case "Salud" -> new Spend(oneOf(random, "Farmacia", "Fisioterapia", "Óptica", "Dentista"),
                    amount(random, 6, 90));
            case "Ropa" -> new Spend(oneOf(random, "Zara", "Decathlon", "Primark", "Mango", "Pull&Bear"),
                    amount(random, 15, 120));
            default -> new Spend(category, amount(random, 5, 50));
        };
    }

    private int income(long userId, YearMonth month, int lastDay, int day, BigDecimal amount, String concept) {
        if (day > lastDay) {
            return 0;
        }
        transactionService.save(userId, TransactionType.INCOME,
                new TransactionCommand(amount, EUR, month.atDay(day), concept, null));
        return 1;
    }

    private int expense(long userId, YearMonth month, int lastDay, int day, BigDecimal amount, String concept,
                        String category, String currency) {
        if (day > lastDay) {
            return 0;
        }
        transactionService.save(userId, TransactionType.EXPENSE,
                new TransactionCommand(amount, currency, month.atDay(day), concept, category));
        return 1;
    }

    private static BigDecimal amount(Random random, double min, double max) {
        return BigDecimal.valueOf(min + random.nextDouble() * (max - min)).setScale(2, RoundingMode.HALF_UP);
    }

    private static String oneOf(Random random, String... options) {
        return options[random.nextInt(options.length)];
    }

    private record Spend(String concept, BigDecimal amount) {
    }
}
