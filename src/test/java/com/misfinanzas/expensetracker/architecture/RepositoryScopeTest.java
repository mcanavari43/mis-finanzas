package com.misfinanzas.expensetracker.architecture;

import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.repository.CategoryBudgetRepository;
import com.misfinanzas.expensetracker.repository.CategoryRepository;
import com.misfinanzas.expensetracker.repository.TransactionRepository;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.repository.CrudRepository;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Spec R5.5: the financial repositories have no method that is not scoped to a
 * user. They extend the bare {@link Repository} (so no inherited
 * {@code findAll}, {@code findById}, {@code deleteById}, {@code count}...) and
 * every method except {@code save} and {@code delete(entity)} takes a
 * {@code userId} (the entity passed to those was loaded or built with its owner).
 */
class RepositoryScopeTest {

    private static final List<Class<?>> FINANCIAL_REPOSITORIES =
            List.of(TransactionRepository.class, CategoryRepository.class, CategoryBudgetRepository.class);
    private static final Set<String> OWNED_BY_THE_ENTITY = Set.of("save", "delete");

    static List<String> unscopedMethods(Class<?> repository) {
        return Arrays.stream(repository.getMethods())
                .filter(method -> !OWNED_BY_THE_ENTITY.contains(method.getName()))
                .filter(method -> Arrays.stream(method.getParameters()).noneMatch(RepositoryScopeTest::isUserId))
                .map(Method::getName)
                .sorted()
                .toList();
    }

    private static boolean isUserId(Parameter parameter) {
        Param param = parameter.getAnnotation(Param.class);
        String name = param != null ? param.value() : parameter.getName();
        return "userId".equals(name) && (parameter.getType() == Long.class || parameter.getType() == long.class);
    }

    @Test
    void financialRepositoriesExtendTheBareRepositoryAndInheritNothingUnscoped() {
        for (Class<?> repository : FINANCIAL_REPOSITORIES) {
            assertThat(Repository.class).as(repository.getSimpleName()).isAssignableFrom(repository);
            assertThat(CrudRepository.class.isAssignableFrom(repository)).as(repository.getSimpleName() + " is CRUD")
                    .isFalse();
            assertThat(repository.getInterfaces()).as(repository.getSimpleName()).containsExactly(Repository.class);
        }
    }

    @Test
    void everyQueryMethodOfTheFinancialRepositoriesTakesAUserId() {
        for (Class<?> repository : FINANCIAL_REPOSITORIES) {
            assertThat(repository.getMethods()).as(repository.getSimpleName() + " has methods").isNotEmpty();
            assertThat(unscopedMethods(repository)).as(repository.getSimpleName()).isEmpty();
        }
    }

    @Test
    void theCheckFlagsUnscopedMethodsAndInheritedCrud() {
        assertThat(unscopedMethods(Leaky.class)).containsExactly("findByNormalizedKey");
        assertThat(unscopedMethods(JpaLeaky.class)).contains("findAll", "findById", "deleteById", "count",
                "existsById");
    }

    private interface Leaky extends Repository<Category, Long> {
        Category save(Category category);

        Optional<Category> findByNormalizedKey(String key);

        Optional<Category> findByIdAndUserId(Long id, Long userId);
    }

    private interface JpaLeaky extends JpaRepository<Category, Long> {
    }
}
