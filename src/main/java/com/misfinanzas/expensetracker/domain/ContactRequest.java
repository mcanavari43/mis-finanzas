package com.misfinanzas.expensetracker.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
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
import java.util.EnumSet;
import java.util.Set;

/**
 * A "Quiero usarla" request sent from the public contact form. It belongs to no account and holds
 * only what the visitor typed, the page language and the date: never an IP address. {@code contact} is the
 * phone number or email address for the chosen {@link ContactChannel}; on requests from before the choice
 * existed the channel is null and {@code contact} is free text.
 */
@Entity
@Table(name = "contact_request")
public class ContactRequest {

    public static final int NAME_MAX = 100;
    public static final int CONTACT_MAX = 200;
    public static final int OTHER_APP_MAX = 100;
    public static final int TEXT_MAX = 2000;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, updatable = false, length = NAME_MAX)
    private String name;

    @Column(nullable = false, updatable = false, length = CONTACT_MAX)
    private String contact;

    /** How the visitor chose to be answered; null for requests sent before the form asked for it. */
    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(updatable = false, length = 10)
    private ContactChannel contactChannel;

    /** How the visitor tracks spending today: one or more ticks, stored as comma-separated names. */
    @Convert(converter = ContactMethodsConverter.class)
    @Column(nullable = false, updatable = false, length = 100)
    private Set<ContactMethod> currentMethods;

    @Column(updatable = false, length = OTHER_APP_MAX)
    private String otherApp;

    @Column(updatable = false, length = TEXT_MAX)
    private String otherAppsFeedback;

    @Column(nullable = false, updatable = false, length = TEXT_MAX)
    private String wish;

    @Column(nullable = false, updatable = false, length = 2)
    private String locale;

    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    private Instant handledAt;

    /** The invitation the admin sent in reply, if any (account_token.id; set to NULL if it is deleted). */
    private Long invitationId;

    protected ContactRequest() {
        // JPA
    }

    public ContactRequest(String name, String contact, ContactChannel contactChannel,
                          Set<ContactMethod> currentMethods, String otherApp, String otherAppsFeedback, String wish, String locale,
                          Instant createdAt) {
        this.name = name;
        this.contact = contact;
        this.contactChannel = contactChannel;
        this.currentMethods = EnumSet.copyOf(currentMethods);
        this.otherApp = otherApp;
        this.otherAppsFeedback = otherAppsFeedback;
        this.wish = wish;
        this.locale = locale;
        this.createdAt = createdAt;
    }

    public Long getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public String getContact() {
        return contact;
    }

    public ContactChannel getContactChannel() {
        return contactChannel;
    }

    public Set<ContactMethod> getCurrentMethods() {
        return currentMethods;
    }

    public String getOtherApp() {
        return otherApp;
    }

    public String getOtherAppsFeedback() {
        return otherAppsFeedback;
    }

    public String getWish() {
        return wish;
    }

    public String getLocale() {
        return locale;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getHandledAt() {
        return handledAt;
    }

    public boolean isHandled() {
        return handledAt != null;
    }

    /** Marks the request as answered at {@code when}, or back to open with {@code null}. */
    public void setHandledAt(Instant when) {
        this.handledAt = when;
    }

    public Long getInvitationId() {
        return invitationId;
    }

    /** Points the request to the invitation sent in reply, replacing an earlier one. */
    public void linkInvitation(long invitationId) {
        this.invitationId = invitationId;
    }

    /** Ids and state only: what a visitor wrote never reaches a log line. */
    @Override
    public String toString() {
        return "ContactRequest{id=" + id + ", handled=" + isHandled() + "}";
    }
}
