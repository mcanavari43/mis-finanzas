package com.misfinanzas.expensetracker.architecture;

import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.repository.CategoryBudgetRepository;
import com.misfinanzas.expensetracker.repository.CategoryRepository;
import com.misfinanzas.expensetracker.repository.IngestTokenRepository;
import com.misfinanzas.expensetracker.repository.TransactionRepository;
import com.misfinanzas.expensetracker.repository.TransactionSeriesRepository;
import com.misfinanzas.expensetracker.repository.UserAiSettingsRepository;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.CrudRepository;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Spec R5.5: the financial repositories have no method that is not scoped to a
 * user. They extend the bare {@link Repository} (so no inherited
 * {@code findAll}, {@code findById}, {@code deleteById}, {@code count}...) and
 * every method except {@code save} and {@code delete(entity)} (whose entity
 * was loaded through a userId-scoped lookup) must really filter by the user:
 * <ul>
 *   <li>it takes a {@code userId} parameter;</li>
 *   <li>a derived query has {@code UserId} in its name;</li>
 *   <li>an explicit {@code @Query} binds {@code :userId} in its WHERE predicate
 *       (an unused parameter does not count).</li>
 * </ul>
 * The behavioural counterpart is {@code RepositoryIsolationTest}.
 */
class RepositoryScopeTest {

    private static final List<Class<?>> TENANT_REPOSITORIES =
            List.of(TransactionRepository.class, CategoryRepository.class, CategoryBudgetRepository.class,
                    UserAiSettingsRepository.class, TransactionSeriesRepository.class, IngestTokenRepository.class);
    private static final Set<String> OWNED_BY_THE_ENTITY = Set.of("save", "delete");
    private static final Pattern WHERE_USER = Pattern.compile("\\buserId\\s*=\\s*:userId\\b");

    static List<String> violations(Class<?> repository) {
        List<String> found = new ArrayList<>();
        for (Method method : repository.getMethods()) {
            if (OWNED_BY_THE_ENTITY.contains(method.getName())) {
                continue;
            }
            String where = repository.getSimpleName() + "." + method.getName();
            if (Arrays.stream(method.getParameters()).noneMatch(RepositoryScopeTest::isUserId)) {
                found.add(where + " takes no userId");
            }
            Query query = method.getAnnotation(Query.class);
            if (query == null) {
                if (!method.getName().contains("UserId")) {
                    found.add(where + " is a derived query without UserId in its name");
                }
            } else if (!filtersByUser(query.value())) {
                found.add(where + " has a @Query without 'userId = :userId' in its WHERE predicate");
            }
        }
        return found.stream().sorted().toList();
    }

    private static boolean filtersByUser(String jpql) {
        int where = jpql.toUpperCase(Locale.ROOT).indexOf("WHERE");
        return where >= 0 && WHERE_USER.matcher(jpql.substring(where)).find();
    }

    private static boolean isUserId(Parameter parameter) {
        Param param = parameter.getAnnotation(Param.class);
        String name = param != null ? param.value() : parameter.getName();
        return "userId".equals(name) && (parameter.getType() == Long.class || parameter.getType() == long.class);
    }

    @Test
    void financialRepositoriesExtendTheBareRepositoryAndInheritNothingUnscoped() {
        for (Class<?> repository : TENANT_REPOSITORIES) {
            assertThat(Repository.class).as(repository.getSimpleName()).isAssignableFrom(repository);
            assertThat(CrudRepository.class.isAssignableFrom(repository)).as(repository.getSimpleName() + " is CRUD")
                    .isFalse();
            assertThat(repository.getInterfaces()).as(repository.getSimpleName()).containsExactly(Repository.class);
        }
    }

    @Test
    void everyQueryMethodOfTheFinancialRepositoriesReallyFiltersByUser() {
        for (Class<?> repository : TENANT_REPOSITORIES) {
            assertThat(repository.getMethods()).as(repository.getSimpleName() + " has methods").isNotEmpty();
            assertThat(violations(repository)).as(repository.getSimpleName()).isEmpty();
        }
    }

    @Test
    void theCheckFlagsUnscopedMethodsAndInheritedCrud() {
        assertThat(violations(Leaky.class)).containsExactly(
                "Leaky.findByNormalizedKey is a derived query without UserId in its name",
                "Leaky.findByNormalizedKey takes no userId");
        assertThat(violations(JpaLeaky.class)).extracting(text -> text.split(" ")[0]).contains("JpaLeaky.findAll",
                "JpaLeaky.findById", "JpaLeaky.deleteById", "JpaLeaky.count", "JpaLeaky.existsById");
    }

    @Test
    void theCheckFlagsAnUnusedUserIdParameterAndAQueryWithoutTheUserPredicate() {
        assertThat(violations(Decorative.class)).containsExactly(
                "Decorative.ignoresIt has a @Query without 'userId = :userId' in its WHERE predicate",
                "Decorative.onlyInSelect has a @Query without 'userId = :userId' in its WHERE predicate",
                "Decorative.wrongBinding has a @Query without 'userId = :userId' in its WHERE predicate");
    }

    @Test
    void theCheckFlagsADerivedNameWithoutUserIdEvenWhenAUserIdParameterExists() {
        assertThat(violations(WrongName.class)).containsExactly(
                "WrongName.findByKey is a derived query without UserId in its name");
    }

    private interface Leaky extends Repository<Category, Long> {
        Category save(Category category);

        Optional<Category> findByNormalizedKey(String key);

        Optional<Category> findByIdAndUserId(Long id, Long userId);

        @Query("SELECT c FROM Category c WHERE c.userId = :userId")
        List<Category> properlyScoped(@Param("userId") Long userId);
    }

    private interface Decorative extends Repository<Category, Long> {
        @Query("SELECT c FROM Category c")
        List<Category> ignoresIt(@Param("userId") Long userId);

        @Query("SELECT c.userId = :userId FROM Category c WHERE c.displayName = 'x'")
        List<Boolean> onlyInSelect(@Param("userId") Long userId);

        @Query("SELECT c FROM Category c WHERE c.userId = :other")
        List<Category> wrongBinding(@Param("userId") Long userId, @Param("other") Long other);
    }

    private interface WrongName extends Repository<Category, Long> {
        Optional<Category> findByKey(Long userId, String key);
    }

    private interface JpaLeaky extends JpaRepository<Category, Long> {
    }
}
