package com.misfinanzas.expensetracker.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * A revocable credential a user's phone automation presents to the ingest endpoint.
 * Only the SHA-256 of the raw token is held ({@link #getTokenHash()}); the raw value
 * exists once, when it is shown to the user. The hash is excluded from {@link #toString()}.
 *
 * <p>{@code lang} (es|it) and {@code zoneId} are a snapshot of the browser that created
 * the token, not a user setting. {@code lastUsedAt} is written by a conditional UPDATE on
 * the repository, not by entity mutation.
 */
@Entity
@Table(name = "ingest_token")
public class IngestToken {

    public enum Status {
        ACTIVE,
        REVOKED
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, updatable = false)
    private Long userId;

    @Column(nullable = false, updatable = false, length = 64)
    private String tokenHash;

    @Column(nullable = false, updatable = false, length = 60)
    private String label;

    @Column(nullable = false, updatable = false, length = 2)
    private String lang;

    @Column(nullable = false, updatable = false, length = 64)
    private String zoneId;

    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    @Column(insertable = false, updatable = false)
    private Instant lastUsedAt;

    private Instant revokedAt;

    protected IngestToken() {
        // JPA
    }

    public IngestToken(Long userId, String tokenHash, String label, String lang, String zoneId, Instant createdAt) {
        this.userId = userId;
        this.tokenHash = tokenHash;
        this.label = label;
        this.lang = lang;
        this.zoneId = zoneId;
        this.createdAt = createdAt;
    }

    public boolean isActive() {
        return revokedAt == null;
    }

    public void revoke(Instant when) {
        this.revokedAt = when;
    }

    public Status status() {
        return isActive() ? Status.ACTIVE : Status.REVOKED;
    }

    public Long getId() {
        return id;
    }

    public Long getUserId() {
        return userId;
    }

    public String getTokenHash() {
        return tokenHash;
    }

    public String getLabel() {
        return label;
    }

    public String getLang() {
        return lang;
    }

    public String getZoneId() {
        return zoneId;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getLastUsedAt() {
        return lastUsedAt;
    }

    public Instant getRevokedAt() {
        return revokedAt;
    }

    @Override
    public String toString() {
        return "IngestToken{id=" + id + ", userId=" + userId + "}";
    }
}
