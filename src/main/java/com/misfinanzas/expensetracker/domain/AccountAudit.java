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
 * One audited event on the accounts: who (actor, absent when a visitor with no account acted), to whom
 * (target, absent for invitations), what and when, plus an optional {@code detail}: a reference such as
 * {@code request:12} or {@code invitation:7}, never a copy of a name or a note. It is an append-only record of metadata and deliberately has no
 * field that could hold a token, a link or a password.
 */
@Entity
@Table(name = "account_audit")
public class AccountAudit {

    /** The width of the {@code detail} column. */
    public static final int MAX_DETAIL_LENGTH = 200;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(updatable = false)
    private Long actorUserId;

    @Column(updatable = false)
    private Long targetUserId;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, updatable = false, length = 24)
    private AuditAction action;

    @Column(updatable = false, length = MAX_DETAIL_LENGTH)
    private String detail;

    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    protected AccountAudit() {
        // JPA
    }

    public AccountAudit(Long actorUserId, Long targetUserId, AuditAction action, Instant createdAt) {
        this(actorUserId, targetUserId, action, null, createdAt);
    }

    public AccountAudit(Long actorUserId, Long targetUserId, AuditAction action, String detail, Instant createdAt) {
        this.actorUserId = actorUserId;
        this.targetUserId = targetUserId;
        this.action = action;
        this.detail = detail;
        this.createdAt = createdAt;
    }

    public Long getId() {
        return id;
    }

    /** The user who acted; null for an anonymous event such as a contact request. */
    public Long getActorUserId() {
        return actorUserId;
    }

    public Long getTargetUserId() {
        return targetUserId;
    }

    public AuditAction getAction() {
        return action;
    }

    public String getDetail() {
        return detail;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    @Override
    public String toString() {
        return "AccountAudit{id=" + id + ", action=" + action + "}";
    }
}
