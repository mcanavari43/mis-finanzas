package com.misfinanzas.expensetracker.repository;

import com.misfinanzas.expensetracker.domain.Transaction;
import com.misfinanzas.expensetracker.domain.TransactionType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

public interface TransactionRepository extends JpaRepository<Transaction, Long> {

    /**
     * Total amount for a given type (EXPENSE or INCOME) within a date range,
     * inclusive on both ends. Backs the dashboard's period income/expense
     * totals. Returns zero (never null) when there are no matching rows.
     */
    @Query("""
            SELECT COALESCE(SUM(t.amount), 0)
            FROM Transaction t
            WHERE t.type = :type
              AND t.date BETWEEN :from AND :to
            """)
    BigDecimal sumAmountByTypeAndPeriod(@Param("type") TransactionType type,
                                         @Param("from") LocalDate from,
                                         @Param("to") LocalDate to);

    /**
     * Per-category expense totals within a date range. Backs the dashboard's
     * category percentage breakdown. Only EXPENSE transactions are included;
     * INCOME has no category.
     */
    @Query("""
            SELECT t.category.id AS categoryId,
                   t.category.displayName AS categoryName,
                   COALESCE(SUM(t.amount), 0) AS total
            FROM Transaction t
            WHERE t.type = com.misfinanzas.expensetracker.domain.TransactionType.EXPENSE
              AND t.date BETWEEN :from AND :to
            GROUP BY t.category.id, t.category.displayName
            """)
    List<CategoryTotal> sumAmountByCategoryAndPeriod(@Param("from") LocalDate from,
                                                      @Param("to") LocalDate to);

    interface CategoryTotal {
        Long getCategoryId();

        String getCategoryName();

        BigDecimal getTotal();
    }
}
