package com.misfinanzas.expensetracker.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

/**
 * A single income or expense record.
 *
 * <p>{@code currency} is stored but never converted or aggregated
 * across currencies (spec: "MUST NOT perform currency conversion or
 * cross-currency aggregation"), defaulting to EUR.
 *
 * <p>{@code category} is required for EXPENSE and nullable for INCOME.
 *
 * <p>{@code userId} is the owner: a plain column, not an association, set once
 * at creation. The database also enforces that the category belongs to the
 * same user (composite foreign key, V5).
 *
 * <p>An installment of an expense paid in installments belongs to a
 * {@link TransactionSeries} and carries its 1-based {@code installmentNumber}
 * (V14); both are set once at creation, and the database only accepts a series
 * of the same user. The concept stays the user's own text: the position
 * ("3/12") is rendered from these fields.
 */
@Entity
@Table(name = "transactions")
public class Transaction {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private Long userId;

    // VARCHAR + CHECK in the schema (V1), not a vendor ENUM: the JDBC type must be
    // pinned or Hibernate's H2 dialect would expect a native ENUM column.
    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 16)
    private TransactionType type;

    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal amount;

    @Column(nullable = false, length = 3)
    private String currency = "EUR";

    @Column(nullable = false)
    private LocalDate date;

    @Column(nullable = false)
    private String concept;

    @ManyToOne
    @JoinColumn(name = "category_id")
    private Category category;

    @ManyToOne
    @JoinColumn(name = "series_id", updatable = false)
    private TransactionSeries series;

    @Column(updatable = false)
    private Integer installmentNumber;

    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    @Column(nullable = false)
    private Instant updatedAt;

    protected Transaction() {
        // JPA
    }

    public Transaction(Long userId, TransactionType type, BigDecimal amount, String currency,
                        LocalDate date, String concept, Category category) {
        this.userId = userId;
        this.type = type;
        this.amount = amount;
        this.currency = currency;
        this.date = date;
        this.concept = concept;
        this.category = category;
    }

    /** The installment {@code installmentNumber} (1-based) of {@code series}, which must be the same user's. */
    public Transaction(Long userId, TransactionType type, BigDecimal amount, String currency,
                       LocalDate date, String concept, Category category, TransactionSeries series,
                       int installmentNumber) {
        this(userId, type, amount, currency, date, concept, category);
        this.series = series;
        this.installmentNumber = installmentNumber;
    }

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        this.createdAt = now;
        this.updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        this.updatedAt = Instant.now();
    }

    public Long getId() {
        return id;
    }

    public Long getUserId() {
        return userId;
    }

    public TransactionType getType() {
        return type;
    }

    public void setType(TransactionType type) {
        this.type = type;
    }

    public BigDecimal getAmount() {
        return amount;
    }

    public void setAmount(BigDecimal amount) {
        this.amount = amount;
    }

    public String getCurrency() {
        return currency;
    }

    public void setCurrency(String currency) {
        this.currency = currency;
    }

    public LocalDate getDate() {
        return date;
    }

    public void setDate(LocalDate date) {
        this.date = date;
    }

    public String getConcept() {
        return concept;
    }

    public void setConcept(String concept) {
        this.concept = concept;
    }

    public Category getCategory() {
        return category;
    }

    public void setCategory(Category category) {
        this.category = category;
    }

    public TransactionSeries getSeries() {
        return series;
    }

    public Integer getInstallmentNumber() {
        return installmentNumber;
    }

    /** True for an installment of a series (rendered with its position, deleted with a scope). */
    public boolean isInstallment() {
        return series != null;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
