package com.misfinanzas.expensetracker.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

/**
 * A group of transactions created together from one plan (V14). For an {@link SeriesKind#INSTALLMENT} series
 * it records the purchase as entered: the total, the number of installments and the date of the first one.
 * The installments themselves are ordinary {@link Transaction} rows pointing at the series with their position;
 * editing one of them later does not change this plan.
 *
 * <p>Immutable once created. {@code userId} is the owner, a plain column like {@link Transaction#getUserId()};
 * the database only lets transactions of the same user join the series (composite foreign key).
 */
@Entity
@Table(name = "transaction_series")
public class TransactionSeries {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private Long userId;

    // VARCHAR + CHECK in the schema, not a vendor ENUM (see Transaction.type).
    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 16, updatable = false)
    private SeriesKind kind;

    @Column(nullable = false, precision = 19, scale = 2, updatable = false)
    private BigDecimal totalAmount;

    @Column(nullable = false, updatable = false)
    private Integer installmentCount;

    @Column(nullable = false, updatable = false)
    private LocalDate startDate;

    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    protected TransactionSeries() {
        // JPA
    }

    private TransactionSeries(Long userId, SeriesKind kind, BigDecimal totalAmount, int installmentCount,
                              LocalDate startDate) {
        this.userId = userId;
        this.kind = kind;
        this.totalAmount = totalAmount;
        this.installmentCount = installmentCount;
        this.startDate = startDate;
    }

    /** An expense of {@code totalAmount} paid in {@code count} installments, the first on {@code startDate}. */
    public static TransactionSeries installments(Long userId, BigDecimal totalAmount, int count, LocalDate startDate) {
        return new TransactionSeries(userId, SeriesKind.INSTALLMENT, totalAmount, count, startDate);
    }

    @PrePersist
    void onCreate() {
        this.createdAt = Instant.now();
    }

    public Long getId() {
        return id;
    }

    public Long getUserId() {
        return userId;
    }

    public SeriesKind getKind() {
        return kind;
    }

    public BigDecimal getTotalAmount() {
        return totalAmount;
    }

    public Integer getInstallmentCount() {
        return installmentCount;
    }

    public LocalDate getStartDate() {
        return startDate;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
