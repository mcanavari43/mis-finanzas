package com.misfinanzas.expensetracker.repository;

import com.misfinanzas.expensetracker.domain.CategoryKind;
import com.misfinanzas.expensetracker.domain.Transaction;
import com.misfinanzas.expensetracker.domain.TransactionType;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * Transactions of one user. Extends the bare {@link Repository} on purpose: no
 * inherited {@code findAll}, {@code findById}, {@code deleteById} or
 * {@code count}, so there is no way to read or change a row without naming its
 * owner. Every method but {@link #save} takes a {@code userId}
 * (see {@code RepositoryScopeTest}).
 */
public interface TransactionRepository extends Repository<Transaction, Long> {

    /**
     * Inserts or updates. This method has no userId: the entity must have been
     * created with its owner or loaded through a userId-scoped lookup
     * ({@link #findByIdAndUserId}) before it is saved, never fetched by a bare id.
     */
    Transaction save(Transaction transaction);

    Optional<Transaction> findByIdAndUserId(Long id, Long userId);

    /** The user's transaction posted with this idempotency key; manual rows have none. */
    Optional<Transaction> findByUserIdAndIngestKey(Long userId, String ingestKey);

    /**
     * The user's ingest-created expenses that match on normalized merchant, amount, currency and date and were
     * created after {@code createdAfter}, newest first: the content window that spots a repeated request when no
     * idempotency key was sent. Manual rows never match (they have no ingest merchant).
     */
    @Query("""
            SELECT t FROM Transaction t
            WHERE t.userId = :userId AND t.source = com.misfinanzas.expensetracker.domain.TransactionSource.INGEST
              AND t.ingestMerchant = :merchant AND t.amount = :amount AND t.currency = :currency
              AND t.date = :date AND t.createdAt > :createdAfter
            ORDER BY t.createdAt DESC, t.id DESC
            """)
    List<Transaction> findIngestedSince(@Param("userId") Long userId, @Param("merchant") String merchant,
                                        @Param("amount") BigDecimal amount, @Param("currency") String currency,
                                        @Param("date") LocalDate date, @Param("createdAfter") Instant createdAfter);

    /**
     * The user's ingested expenses still waiting for a review within a date range (inclusive), newest first; backs
     * the ledger "to review" filter.
     */
    @Query("""
            SELECT t FROM Transaction t
            WHERE t.userId = :userId AND t.needsReview = true AND t.date BETWEEN :from AND :to
            ORDER BY t.date DESC, t.id DESC
            """)
    List<Transaction> findNeedingReview(@Param("userId") Long userId, @Param("from") LocalDate from,
                                        @Param("to") LocalDate to);

    /** How many rows {@link #findNeedingReview} would return. */
    @Query("""
            SELECT COUNT(t) FROM Transaction t
            WHERE t.userId = :userId AND t.needsReview = true AND t.date BETWEEN :from AND :to
            """)
    long countNeedingReview(@Param("userId") Long userId, @Param("from") LocalDate from, @Param("to") LocalDate to);

    /** Deletes the user's row; returns 0 when the id is unknown or belongs to someone else. */
    @Transactional
    @Modifying
    @Query("DELETE FROM Transaction t WHERE t.id = :id AND t.userId = :userId")
    int deleteByIdAndUserId(@Param("id") Long id, @Param("userId") Long userId);

    @Transactional
    @Modifying
    @Query("DELETE FROM Transaction t WHERE t.userId = :userId")
    int deleteAllByUserId(@Param("userId") Long userId);

    long countByUserId(Long userId);

    /** Whether the user has any transaction at all; backs the first-transaction analytics event. */
    boolean existsByUserId(Long userId);

    /**
     * Deletes the user's installments of a series from position {@code fromNumber} on ("this and the following
     * ones"); returns the number deleted, 0 for another user's series.
     */
    @Transactional
    @Modifying
    @Query("""
            DELETE FROM Transaction t
            WHERE t.userId = :userId AND t.series.id = :seriesId AND t.installmentNumber >= :fromNumber
            """)
    int deleteSeriesFrom(@Param("userId") Long userId, @Param("seriesId") Long seriesId,
                         @Param("fromNumber") int fromNumber);

    long countByUserIdAndCategoryId(Long userId, Long categoryId);

    /** Number of transactions per category of the user (categories without any are absent). */
    @Query("""
            SELECT t.category.id AS categoryId, COUNT(t) AS count
            FROM Transaction t
            WHERE t.userId = :userId AND t.category IS NOT NULL
            GROUP BY t.category.id
            """)
    List<CategoryCount> countPerCategory(@Param("userId") Long userId);

    /**
     * Moves every transaction of the user from one category to another (both the user's, loaded through a
     * userId-scoped lookup). Returns the number of rows moved.
     */
    @Transactional
    @Modifying(flushAutomatically = true)
    @Query("UPDATE Transaction t SET t.category = :target WHERE t.userId = :userId AND t.category = :source")
    int moveToCategory(@Param("userId") Long userId,
                       @Param("source") com.misfinanzas.expensetracker.domain.Category source,
                       @Param("target") com.misfinanzas.expensetracker.domain.Category target);

    /**
     * Ledger rows within a date range (inclusive), newest first; same-day
     * rows ordered by id so the most recently entered one comes first.
     */
    List<Transaction> findByUserIdAndDateBetweenOrderByDateDescIdDesc(Long userId, LocalDate from, LocalDate to);

    /**
     * Per currency and type totals and row counts within a date range. Backs
     * the ledger summary strip; amounts are never summed across currencies.
     */
    @Query("""
            SELECT t.currency AS currency, t.type AS type,
                   COALESCE(SUM(t.amount), 0) AS total, COUNT(t) AS count
            FROM Transaction t
            WHERE t.userId = :userId AND t.date BETWEEN :from AND :to
            GROUP BY t.currency, t.type
            """)
    List<CurrencyTypeTotal> sumByCurrencyAndTypeInPeriod(@Param("userId") Long userId,
                                                         @Param("from") LocalDate from,
                                                         @Param("to") LocalDate to);

    /**
     * Total amount for a given type (EXPENSE or INCOME) and currency within a
     * date range, inclusive on both ends. Backs the dashboard's period
     * income/expense totals. Scoped to a single currency because amounts are
     * never converted or summed across currencies. Returns zero (never null)
     * when there are no matching rows.
     */
    @Query("""
            SELECT COALESCE(SUM(t.amount), 0)
            FROM Transaction t
            WHERE t.userId = :userId
              AND t.type = :type
              AND t.currency = :currency
              AND t.date BETWEEN :from AND :to
            """)
    BigDecimal sumAmountByTypeAndPeriod(@Param("userId") Long userId,
                                         @Param("type") TransactionType type,
                                         @Param("currency") String currency,
                                         @Param("from") LocalDate from,
                                         @Param("to") LocalDate to);

    /**
     * Per-category expense totals for one currency within a date range. Backs
     * the dashboard's category percentage breakdown. Only EXPENSE transactions
     * are included; INCOME has no category. Each row carries the category's kind for the fixed/variable split.
     */
    @Query("""
            SELECT t.category.id AS categoryId,
                   t.category.displayName AS categoryName,
                   t.category.colorSlot AS colorSlot,
                   t.category.kind AS kind,
                   COALESCE(SUM(t.amount), 0) AS total
            FROM Transaction t
            WHERE t.userId = :userId
              AND t.type = com.misfinanzas.expensetracker.domain.TransactionType.EXPENSE
              AND t.currency = :currency
              AND t.date BETWEEN :from AND :to
            GROUP BY t.category.id, t.category.displayName, t.category.colorSlot, t.category.kind
            """)
    List<CategoryTotal> sumAmountByCategoryAndPeriod(@Param("userId") Long userId,
                                                      @Param("currency") String currency,
                                                      @Param("from") LocalDate from,
                                                      @Param("to") LocalDate to);

    /**
     * Distinct currencies used by any transaction within a date range, most
     * used first (ties broken alphabetically). Backs the dashboard's currency
     * selector.
     */
    @Query("""
            SELECT t.currency
            FROM Transaction t
            WHERE t.userId = :userId AND t.date BETWEEN :from AND :to
            GROUP BY t.currency
            ORDER BY COUNT(t) DESC, t.currency ASC
            """)
    List<String> findCurrenciesByPeriod(@Param("userId") Long userId,
                                        @Param("from") LocalDate from,
                                        @Param("to") LocalDate to);

    /**
     * Expense totals per category and calendar month for one currency within
     * a date range. Backs the monthly insights (current month, previous month
     * and trailing average) without loading individual rows.
     */
    @Query("""
            SELECT t.category.id AS categoryId,
                   t.category.displayName AS categoryName,
                   t.category.normalizedKey AS categoryKey,
                   YEAR(t.date) AS year,
                   MONTH(t.date) AS month,
                   COALESCE(SUM(t.amount), 0) AS total
            FROM Transaction t
            WHERE t.userId = :userId
              AND t.type = com.misfinanzas.expensetracker.domain.TransactionType.EXPENSE
              AND t.currency = :currency
              AND t.date BETWEEN :from AND :to
            GROUP BY t.category.id, t.category.displayName, t.category.normalizedKey, YEAR(t.date), MONTH(t.date)
            """)
    List<CategoryMonthTotal> sumExpensesByCategoryAndMonth(@Param("userId") Long userId,
                                                           @Param("currency") String currency,
                                                           @Param("from") LocalDate from,
                                                           @Param("to") LocalDate to);

    /**
     * Expense totals and row counts per (case-insensitive) concept and
     * calendar month for one currency within a date range. Backs
     * recurring-charge detection; the result is bounded by distinct concepts
     * times months. Expenses without a description are left out: they have
     * nothing in common, so grouping them would invent a recurring charge.
     */
    @Query("""
            SELECT LOWER(TRIM(t.concept)) AS conceptKey,
                   MIN(t.concept) AS concept,
                   YEAR(t.date) AS year,
                   MONTH(t.date) AS month,
                   COALESCE(SUM(t.amount), 0) AS total,
                   COUNT(t) AS count
            FROM Transaction t
            WHERE t.userId = :userId
              AND t.type = com.misfinanzas.expensetracker.domain.TransactionType.EXPENSE
              AND t.currency = :currency
              AND t.date BETWEEN :from AND :to
              AND TRIM(t.concept) <> ''
            GROUP BY LOWER(TRIM(t.concept)), YEAR(t.date), MONTH(t.date)
            """)
    List<ConceptMonthTotal> sumExpensesByConceptAndMonth(@Param("userId") Long userId,
                                                         @Param("currency") String currency,
                                                         @Param("from") LocalDate from,
                                                         @Param("to") LocalDate to);

    /** Date of the first expense ever recorded in a currency, or null when there is none. */
    @Query("""
            SELECT MIN(t.date)
            FROM Transaction t
            WHERE t.userId = :userId
              AND t.type = com.misfinanzas.expensetracker.domain.TransactionType.EXPENSE
              AND t.currency = :currency
            """)
    LocalDate findEarliestExpenseDate(@Param("userId") Long userId, @Param("currency") String currency);

    /** The five largest single expenses in one currency within a date range. */
    List<Transaction> findTop5ByUserIdAndTypeAndCurrencyAndDateBetweenOrderByAmountDescIdDesc(
            Long userId, TransactionType type, String currency, LocalDate from, LocalDate to);

    interface CategoryMonthTotal {
        Long getCategoryId();

        String getCategoryName();

        String getCategoryKey();

        Integer getYear();

        Integer getMonth();

        BigDecimal getTotal();
    }

    interface ConceptMonthTotal {
        String getConceptKey();

        String getConcept();

        Integer getYear();

        Integer getMonth();

        BigDecimal getTotal();

        Long getCount();
    }

    interface CurrencyTypeTotal {
        String getCurrency();

        TransactionType getType();

        BigDecimal getTotal();

        Long getCount();
    }

    interface CategoryCount {
        Long getCategoryId();

        Long getCount();
    }

    interface CategoryTotal {
        Long getCategoryId();

        String getCategoryName();

        Integer getColorSlot();

        CategoryKind getKind();

        BigDecimal getTotal();
    }
}
