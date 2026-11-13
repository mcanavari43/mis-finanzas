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
 * A single-use, expiring, revocable token. Only the SHA-256 of the raw token
 * is held ({@link #getTokenHash()}); the raw value exists once, when it is
 * shown to the admin. The hash is excluded from {@link #toString()}.
 *
 * <p>Redemption and revocation are conditional UPDATEs on the repository, not
 * entity mutations, so they stay atomic under concurrency.
 */
@Entity
@Table(name = "account_token")
public class AccountToken {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, updatable = false, length = 20)
    private TokenPurpose purpose;

    @Column(nullable = false, updatable = false, length = 64)
    private String tokenHash;

    /** The target account of a reset or verification; null for invitations. */
    @Column(updatable = false)
    private Long userId;

    @Column(nullable = false, updatable = false)
    private long createdBy;

    @Column(updatable = false, length = 100)
    private String label;

    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    @Column(nullable = false, updatable = false)
    private Instant expiresAt;

    @Column(insertable = false, updatable = false)
    private Instant usedAt;

    @Column(insertable = false, updatable = false)
    private Instant revokedAt;

    protected AccountToken() {
        // JPA
    }

    private AccountToken(TokenPurpose purpose, String tokenHash, Long userId, long createdBy, String label,
                         Instant createdAt, Instant expiresAt) {
        this.purpose = purpose;
        this.tokenHash = tokenHash;
        this.userId = userId;
        this.createdBy = createdBy;
        this.label = label;
        this.createdAt = createdAt;
        this.expiresAt = expiresAt;
    }

    public static AccountToken invitation(String tokenHash, long createdBy, String label, Instant createdAt,
                                          Instant expiresAt) {
        return new AccountToken(TokenPurpose.INVITATION, tokenHash, null, createdBy, label, createdAt, expiresAt);
    }

    public static AccountToken passwordReset(String tokenHash, long targetUserId, long createdBy, Instant createdAt,
                                             Instant expiresAt) {
        return new AccountToken(TokenPurpose.PASSWORD_RESET, tokenHash, targetUserId, createdBy, null, createdAt,
                expiresAt);
    }

    /** A verification link for the account's own address; the account is both target and creator. */
    public static AccountToken emailVerification(String tokenHash, long userId, Instant createdAt, Instant expiresAt) {
        return new AccountToken(TokenPurpose.EMAIL_VERIFICATION, tokenHash, userId, userId, null, createdAt,
                expiresAt);
    }

    public Long getId() {
        return id;
    }

    public TokenPurpose getPurpose() {
        return purpose;
    }

    public String getTokenHash() {
        return tokenHash;
    }

    public Long getUserId() {
        return userId;
    }

    public long getCreatedBy() {
        return createdBy;
    }

    public String getLabel() {
        return label;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public Instant getUsedAt() {
        return usedAt;
    }

    public Instant getRevokedAt() {
        return revokedAt;
    }

    @Override
    public String toString() {
        return "AccountToken{id=" + id + ", purpose=" + purpose + "}";
    }
}
