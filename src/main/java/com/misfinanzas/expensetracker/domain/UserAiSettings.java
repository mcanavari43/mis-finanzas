package com.misfinanzas.expensetracker.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;

/**
 * A user's receipt-reading provider and encrypted API key (one row per user,
 * keyed by the user id). Only the ciphertext and a 4-character hint are kept;
 * {@link #toString()} prints neither.
 */
@Entity
@Table(name = "user_ai_settings")
public class UserAiSettings {

    @Id
    @Column(name = "user_id")
    private Long userId;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 16)
    private AiProvider provider;

    @Column(nullable = false, length = 1024)
    private String apiKeyCiphertext;

    @Column(nullable = false, length = 4)
    private String keyHint;

    @Column(nullable = false)
    private Instant updatedAt;

    protected UserAiSettings() {
        // JPA
    }

    public UserAiSettings(long userId, AiProvider provider, String apiKeyCiphertext, String keyHint,
                          Instant updatedAt) {
        this.userId = userId;
        this.provider = provider;
        this.apiKeyCiphertext = apiKeyCiphertext;
        this.keyHint = keyHint;
        this.updatedAt = updatedAt;
    }

    public void replace(AiProvider provider, String apiKeyCiphertext, String keyHint, Instant updatedAt) {
        this.provider = provider;
        this.apiKeyCiphertext = apiKeyCiphertext;
        this.keyHint = keyHint;
        this.updatedAt = updatedAt;
    }

    public Long getUserId() {
        return userId;
    }

    public AiProvider getProvider() {
        return provider;
    }

    public String getApiKeyCiphertext() {
        return apiKeyCiphertext;
    }

    public String getKeyHint() {
        return keyHint;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    @Override
    public String toString() {
        return "UserAiSettings{userId=" + userId + ", provider=" + provider + "}";
    }
}
