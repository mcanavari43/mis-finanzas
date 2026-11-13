package com.misfinanzas.expensetracker.repository;

import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.domain.CategoryBudget;
import com.misfinanzas.expensetracker.domain.Transaction;
import com.misfinanzas.expensetracker.domain.TransactionSeries;
import com.misfinanzas.expensetracker.domain.TransactionType;
import com.misfinanzas.expensetracker.support.Owners;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.repository.query.Param;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Behavioural proof of tenant isolation for every read method of the
 * financial repositories. User B owns a full data set (transaction, category,
 * budget, installment series) and user A owns nothing, so any row a method returns for A is B's.
 * The methods are found by reflection and their arguments are chosen by
 * parameter name, so a new read method either is covered automatically or fails
 * the build until its arguments are mapped here. The same arguments with B's id
 * must return data, which proves the call actually matches B's rows.
 */
@DataJpaTest
class RepositoryIsolationTest {

    private static final LocalDate FROM = LocalDate.of(2026, 6, 1);
    private static final LocalDate TO = LocalDate.of(2026, 6, 30);
    private static final Set<String> NOT_READS = Set.of("save", "delete");

    private static final LocalDate BUDGET_MONTH = LocalDate.of(2026, 6, 1);
    private static final LocalDate INGESTED_DATE = LocalDate.of(2026, 6, 11);
    private static final BigDecimal INGESTED_AMOUNT = new BigDecimal("55.00");

    @Autowired
    private TransactionRepository transactions;

    @Autowired
    private CategoryRepository categories;

    @Autowired
    private CategoryBudgetRepository budgets;

    @Autowired
    private TransactionSeriesRepository series;

    @Autowired
    private UserRepository users;

    private long userA;
    private long userB;
    private Map<String, Object> idsOfB;

    @BeforeEach
    void userBOwnsEverythingAndUserAOwnsNothing() {
        userA = Owners.create(users, "a@example.com");
        userB = Owners.create(users, "b@example.com");
        Category category = categories.save(new Category(userB, "Supermercado", "supermercado"));
        Transaction expense = transactions.save(new Transaction(userB, TransactionType.EXPENSE,
                new BigDecimal("987654.32"), "EUR", LocalDate.of(2026, 6, 10), "Theirs", category));
        CategoryBudget budget = budgets.save(new CategoryBudget(userB, category, "EUR", BUDGET_MONTH, new BigDecimal("999.00")));
        TransactionSeries installments = series.save(TransactionSeries.installments(userB, new BigDecimal("200.00"), 2,
                LocalDate.of(2026, 6, 20)));
        transactions.save(new Transaction(userB, TransactionType.EXPENSE, new BigDecimal("100.00"), "EUR",
                LocalDate.of(2026, 6, 20), "Their TV", category, installments, 1));
        transactions.save(Transaction.ingested(userB, INGESTED_AMOUNT, "EUR", INGESTED_DATE, "Theirs", category,
                "theirs-key", "theirs", Instant.parse("2026-06-11T10:00:00Z")));
        idsOfB = Map.of("transactionId", expense.getId(), "categoryId", category.getId(), "budgetId", budget.getId(),
                "seriesId", installments.getId());
    }

    private List<Object[]> readMethods() {
        List<Object[]> reads = new ArrayList<>();
        for (Object repository : List.of(transactions, categories, budgets, series)) {
            Class<?> type = repositoryInterface(repository);
            for (Method method : type.getMethods()) {
                if (!NOT_READS.contains(method.getName()) && !method.isAnnotationPresent(Modifying.class)) {
                    reads.add(new Object[] {repository, type, method});
                }
            }
        }
        return reads;
    }

    private static Class<?> repositoryInterface(Object proxy) {
        return Arrays.stream(proxy.getClass().getInterfaces())
                .filter(i -> i.getSimpleName().endsWith("Repository") && i.getPackageName().endsWith(".repository"))
                .findFirst().orElseThrow();
    }

    private Object[] argumentsFor(Class<?> repository, Method method, long owner) {
        Parameter[] parameters = method.getParameters();
        Object[] arguments = new Object[parameters.length];
        for (int i = 0; i < parameters.length; i++) {
            Param param = parameters[i].getAnnotation(Param.class);
            String name = param != null ? param.value() : parameters[i].getName();
            arguments[i] = switch (name) {
                case "userId" -> owner;
                case "id" -> repository == TransactionRepository.class ? idsOfB.get("transactionId")
                        : repository == CategoryRepository.class ? idsOfB.get("categoryId")
                        : repository == TransactionSeriesRepository.class ? idsOfB.get("seriesId")
                        : idsOfB.get("budgetId");
                case "categoryId" -> idsOfB.get("categoryId");
                case "seriesId" -> idsOfB.get("seriesId");
                case "from" -> FROM;
                case "to" -> TO;
                case "month", "effectiveFrom" -> BUDGET_MONTH;
                case "type" -> TransactionType.EXPENSE;
                case "currency" -> "EUR";
                case "normalizedKey" -> "supermercado";
                case "ingestKey" -> "theirs-key";
                case "merchant" -> "theirs";
                case "amount" -> INGESTED_AMOUNT;
                case "date" -> INGESTED_DATE;
                case "createdAfter" -> Instant.EPOCH;
                default -> throw new AssertionError("Map the argument '" + name + "' of " + repository.getSimpleName()
                        + "." + method.getName() + " in RepositoryIsolationTest");
            };
        }
        return arguments;
    }

    private static Object call(Object repository, Method method, Object[] arguments) {
        try {
            return method.invoke(repository, arguments);
        } catch (InvocationTargetException e) {
            throw new AssertionError(method.getName() + " failed", e.getCause());
        } catch (IllegalAccessException e) {
            throw new AssertionError(e);
        }
    }

    private static boolean isEmptyResult(Object result) {
        return switch (result) {
            case null -> true;
            case Optional<?> optional -> optional.isEmpty();
            case Collection<?> collection -> collection.isEmpty();
            case BigDecimal number -> number.signum() == 0;
            case Number number -> number.longValue() == 0;
            case Boolean exists -> !exists;
            default -> false;
        };
    }

    @Test
    void everyReadMethodIsCoveredAndReturnsNothingOfAnotherUsersForTheCaller() {
        List<Object[]> reads = readMethods();
        assertThat(reads).as("read methods found by reflection").hasSizeGreaterThanOrEqualTo(15);

        for (Object[] read : reads) {
            Class<?> type = (Class<?>) read[1];
            Method method = (Method) read[2];
            Object repository = read[0];
            Class<?> key = type;

            Object forA = call(repository, method, argumentsFor(key, method, userA));
            assertThat(isEmptyResult(forA)).as("%s.%s leaked B's data to A: %s", type.getSimpleName(),
                    method.getName(), forA).isTrue();
        }
    }

    @Test
    void theSameCallsWithTheOwnersIdDoReturnTheData_soTheIsolationCheckIsNotVacuous() {
        for (Object[] read : readMethods()) {
            Class<?> type = (Class<?>) read[1];
            Method method = (Method) read[2];

            Object forB = call(read[0], method, argumentsFor(type, method, userB));

            assertThat(isEmptyResult(forB)).as("%s.%s found nothing for the owner: the arguments do not match B's"
                    + " rows", type.getSimpleName(), method.getName()).isFalse();
        }
    }
}
