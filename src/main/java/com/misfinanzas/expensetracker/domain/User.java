package com.misfinanzas.expensetracker.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;

/**
 * An account. The email (trimmed and lower-cased by the caller) is the login
 * name and is immutable once stored. Only the BCrypt hash is kept, never the
 * password, and it is excluded from {@link #toString()}.
 */
@Entity
@Table(name = "users")
public class User {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, updatable = false, length = 254)
    private String email;

    @Column(nullable = false, length = 100)
    private String passwordHash;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 16)
    private UserRole role;

    @Column(nullable = false)
    private boolean enabled = true;

    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    private Instant lastLoginAt;

    /** The insights tone ({@code passive}, {@code normal}, {@code angry}); changed only through the repository. */
    @Column(nullable = false, insertable = false, updatable = false, length = 16)
    private String tone = "normal";

    /**
     * When this account's password was last reset through a link an admin issued, or null. Written by
     * the reset redemption (slice S6b, which also shows the user a notice); nothing sets it yet, so it
     * is a read-only mapping here.
     */
    @Column(insertable = false, updatable = false)
    private Instant passwordResetByAdminAt;

    /**
     * The ISO 4217 code new movements start with, or null for "automatic" (derived from the viewer's time zone,
     * see {@code DefaultCurrency}). Changed only through the repository, like the tone.
     */
    @Column(insertable = false, updatable = false, length = 3)
    private String defaultCurrency;

    protected User() {
        // JPA
    }

    public User(String email, String passwordHash, UserRole role, Instant createdAt) {
        this.email = email;
        this.passwordHash = passwordHash;
        this.role = role;
        this.createdAt = createdAt;
    }

    public Long getId() {
        return id;
    }

    public String getEmail() {
        return email;
    }

    public String getPasswordHash() {
        return passwordHash;
    }

    public UserRole getRole() {
        return role;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getLastLoginAt() {
        return lastLoginAt;
    }

    public Instant getPasswordResetByAdminAt() {
        return passwordResetByAdminAt;
    }

    public String getTone() {
        return tone;
    }

    public String getDefaultCurrency() {
        return defaultCurrency;
    }

    @Override
    public String toString() {
        return "User{id=" + id + ", role=" + role + ", enabled=" + enabled + "}";
    }
}
