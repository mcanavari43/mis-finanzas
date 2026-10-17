package com.misfinanzas.expensetracker.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * One version of the monthly spending limit of a category in one currency (amounts are never converted across
 * currencies). The limit applies from {@link #getEffectiveFrom()} (the first day of a month) until a later
 * version of the same category and currency; a {@code null} limit is a tombstone: no budget from that month on.
 * Schema owned by Flyway V3 and V13.
 */
@Entity
@Table(name = "category_budgets", uniqueConstraints = @UniqueConstraint(columnNames = {"user_id", "category_id", "currency", "effective_from"}))
public class CategoryBudget {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** Effective date of the versions that existed before budgets were versioned: they apply to every month. */
    public static final LocalDate FROM_THE_BEGINNING = LocalDate.of(1900, 1, 1);

    @Column(name = "user_id", nullable = false, updatable = false)
    private Long userId;

    @ManyToOne(fetch = FetchType.EAGER, optional = false)
    @JoinColumn(name = "category_id", nullable = false)
    private Category category;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(nullable = false, length = 3)
    private String currency;

    @Column(name = "effective_from", nullable = false, updatable = false)
    private LocalDate effectiveFrom;

    /** {@code null} means no budget from {@link #effectiveFrom} on. */
    @Column(name = "monthly_limit", precision = 19, scale = 2)
    private BigDecimal monthlyLimit;

    protected CategoryBudget() {
        // JPA
    }

    public CategoryBudget(Long userId, Category category, String currency, LocalDate effectiveFrom,
                          BigDecimal monthlyLimit) {
        this.userId = userId;
        this.category = category;
        this.currency = currency;
        this.effectiveFrom = effectiveFrom;
        this.monthlyLimit = monthlyLimit;
    }

    public Long getId() {
        return id;
    }

    public Long getUserId() {
        return userId;
    }

    public Category getCategory() {
        return category;
    }

    /** Moves the budget to another category of the same user (used when merging categories). */
    public void setCategory(Category category) {
        this.category = category;
    }

    public String getCurrency() {
        return currency;
    }

    public LocalDate getEffectiveFrom() {
        return effectiveFrom;
    }

    /** True when this version says "no budget" from its month on. */
    public boolean isTombstone() {
        return monthlyLimit == null;
    }

    public BigDecimal getMonthlyLimit() {
        return monthlyLimit;
    }

    public void setMonthlyLimit(BigDecimal monthlyLimit) {
        this.monthlyLimit = monthlyLimit;
    }
}
