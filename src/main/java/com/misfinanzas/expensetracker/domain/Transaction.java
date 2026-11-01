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
 *
 * <p>A transaction posted by the ingest endpoint (V18) has {@code source} INGEST, starts
 * with {@code needsReview} set until the user reviews it, and may carry the client's
 * {@code ingestKey} (unique per user) and the normalized merchant used to spot duplicates.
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

    @Column(nullable = false)
    private boolean needsReview = false;

    // VARCHAR + CHECK in the schema (V18), pinned like type above.
    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, updatable = false, length = 16)
    private TransactionSource source = TransactionSource.MANUAL;

    @Column(updatable = false, length = 100)
    private String ingestKey;

    @Column(updatable = false)
    private String ingestMerchant;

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

    /**
     * An expense posted by the ingest endpoint, flagged for review. {@code createdAt} is given
     * (from the clock) because the duplicate window compares against it.
     */
    public static Transaction ingested(long userId, BigDecimal amount, String currency, LocalDate date,
                                       String concept, Category category, String ingestKey, String ingestMerchant,
                                       Instant createdAt) {
        Transaction transaction = new Transaction(userId, TransactionType.EXPENSE, amount, currency, date, concept,
                category);
        transaction.source = TransactionSource.INGEST;
        transaction.needsReview = true;
        transaction.ingestKey = ingestKey;
        transaction.ingestMerchant = ingestMerchant;
        transaction.createdAt = createdAt;
        transaction.updatedAt = createdAt;
        return transaction;
    }

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        if (createdAt == null) {
            this.createdAt = now;
        }
        if (updatedAt == null) {
            this.updatedAt = this.createdAt;
        }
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

    public boolean isNeedsReview() {
        return needsReview;
    }

    /** Clears the review flag; idempotent. */
    public void markReviewed() {
        this.needsReview = false;
    }

    public TransactionSource getSource() {
        return source;
    }

    public String getIngestKey() {
        return ingestKey;
    }

    public String getIngestMerchant() {
        return ingestMerchant;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
