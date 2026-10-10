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
 * One admin action on the accounts: who (actor), to whom (target, absent for invitations), what and
 * when. It is an append-only record of metadata and deliberately has no field that could hold a
 * token, a link or a password.
 */
@Entity
@Table(name = "account_audit")
public class AccountAudit {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, updatable = false)
    private long actorUserId;

    @Column(updatable = false)
    private Long targetUserId;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, updatable = false, length = 24)
    private AuditAction action;

    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    protected AccountAudit() {
        // JPA
    }

    public AccountAudit(long actorUserId, Long targetUserId, AuditAction action, Instant createdAt) {
        this.actorUserId = actorUserId;
        this.targetUserId = targetUserId;
        this.action = action;
        this.createdAt = createdAt;
    }

    public Long getId() {
        return id;
    }

    public long getActorUserId() {
        return actorUserId;
    }

    public Long getTargetUserId() {
        return targetUserId;
    }

    public AuditAction getAction() {
        return action;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    @Override
    public String toString() {
        return "AccountAudit{id=" + id + ", action=" + action + "}";
    }
}
