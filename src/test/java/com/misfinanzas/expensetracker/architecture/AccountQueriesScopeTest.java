package com.misfinanzas.expensetracker.architecture;

import com.misfinanzas.expensetracker.repository.AccountAuditRepository;
import com.misfinanzas.expensetracker.repository.AccountTokenRepository;
import com.misfinanzas.expensetracker.repository.TransactionRepository;
import com.misfinanzas.expensetracker.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.Query;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The account repositories (the only ones admin code may use) must never read the financial tables, even
 * through a hand-written query: no {@code @Query} on them mentions transactions, categories, budgets or the
 * AI settings, by table name or by entity name.
 */
class AccountQueriesScopeTest {

    private static final Pattern FINANCIAL = Pattern.compile(
            "\\b(transactions?|categor(y|ies)|category_?budgets?|user_?ai_?settings)\\b", Pattern.CASE_INSENSITIVE);

    static List<String> violations(Class<?> repository) {
        List<String> found = new ArrayList<>();
        for (Method method : repository.getMethods()) {
            Query query = method.getAnnotation(Query.class);
            if (query != null && FINANCIAL.matcher(query.value() + " " + query.countQuery()).find()) {
                found.add(repository.getSimpleName() + "." + method.getName());
            }
        }
        return found;
    }

    @Test
    void theAccountRepositoriesNeverQueryFinancialTables() {
        for (Class<?> repository : List.of(UserRepository.class, AccountTokenRepository.class,
                AccountAuditRepository.class)) {
            assertThat(violations(repository)).as(repository.getSimpleName()).isEmpty();
        }
    }

    @Test
    void theScannerDoesFlagAFinancialRepository() {
        assertThat(violations(TransactionRepository.class)).isNotEmpty();
    }

    @Test
    void theAccountRepositoriesDoHaveQueriesSoTheScanIsNotVacuous() {
        long queries = List.of(UserRepository.class, AccountTokenRepository.class).stream()
                .flatMap(repository -> java.util.Arrays.stream(repository.getMethods()))
                .filter(method -> method.getAnnotation(Query.class) != null).count();

        assertThat(queries).isGreaterThan(8);
    }
}
