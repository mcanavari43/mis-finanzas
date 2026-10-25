package com.misfinanzas.expensetracker.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * A free-form expense category, suggested by the receipt extraction
 * pipeline (or typed by the user) and reused across transactions.
 *
 * <p>{@code normalizedKey} is the case/accent/whitespace-insensitive
 * identity used to silently merge near-duplicate category names
 * (e.g. "Super" and "Supermercado"). Normalization logic itself lives
 * in the service layer (CategoryNormalizer, later phase); this entity
 * only stores and enforces uniqueness on the resulting key.
 *
 * <p>Categories belong to one user and are unique per user: two users may
 * both have "Supermercado".
 *
 * <p>{@code colorSlot} (1-12) is the category's own colour, an index into the
 * palette of app.css; it survives renames and merges into this category.
 *
 * <p>{@code kind} marks a fixed or a variable expense; every category starts VARIABLE and only the user changes it.
 */
@Entity
@Table(name = "categories", uniqueConstraints = @UniqueConstraint(columnNames = {"user_id", "normalized_key"}))
public class Category {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private Long userId;

    @Column(nullable = false)
    private String displayName;

    @Column(name = "normalized_key", nullable = false)
    private String normalizedKey;

    @JdbcTypeCode(SqlTypes.SMALLINT)
    @Column(name = "color_slot", nullable = false)
    private int colorSlot = 1;

    // VARCHAR + CHECK in the schema, not a vendor ENUM (see Transaction.type).
    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 16)
    private CategoryKind kind = CategoryKind.VARIABLE;

    protected Category() {
        // JPA
    }

    /** A category with the first colour slot; the application picks a slot with the four-argument form. */
    public Category(Long userId, String displayName, String normalizedKey) {
        this(userId, displayName, normalizedKey, 1);
    }

    public Category(Long userId, String displayName, String normalizedKey, int colorSlot) {
        this.userId = userId;
        this.displayName = displayName;
        this.normalizedKey = normalizedKey;
        this.colorSlot = colorSlot;
    }

    public Long getId() {
        return id;
    }

    public Long getUserId() {
        return userId;
    }

    public String getDisplayName() {
        return displayName;
    }

    public void setDisplayName(String displayName) {
        this.displayName = displayName;
    }

    public String getNormalizedKey() {
        return normalizedKey;
    }

    public void setNormalizedKey(String normalizedKey) {
        this.normalizedKey = normalizedKey;
    }

    public int getColorSlot() {
        return colorSlot;
    }

    public void setColorSlot(int colorSlot) {
        this.colorSlot = colorSlot;
    }

    public CategoryKind getKind() {
        return kind;
    }

    public void setKind(CategoryKind kind) {
        this.kind = kind;
    }
}
