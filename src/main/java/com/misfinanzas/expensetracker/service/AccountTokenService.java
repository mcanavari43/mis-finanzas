package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.domain.AccountToken;
import com.misfinanzas.expensetracker.domain.TokenPurpose;
import com.misfinanzas.expensetracker.repository.AccountTokenRepository;
import com.misfinanzas.expensetracker.security.TokenCodec;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Issues, checks, redeems and revokes account tokens (invitations, password
 * resets and email verifications). The raw token is returned once by {@link #issueInvitation} or
 * {@link #issuePasswordReset} and never stored or logged; the
 * database only ever sees its SHA-256.
 *
 * <p>{@link #redeem} is a single conditional UPDATE (see
 * {@link AccountTokenRepository#redeem}): call it inside the transaction that
 * performs the side effect, so a later failure rolls the redemption back.
 */
public class AccountTokenService {

    /** The longest raw token worth looking up (a real one is 43 characters). */
    static final int MAX_RAW_LENGTH = 128;
    static final int MAX_LABEL_LENGTH = 100;
    /** The longest an invitation or reset link may be configured to stay valid. */
    static final Duration MAX_TTL = Duration.ofHours(48);

    /** A freshly issued invitation; {@code rawToken} is shown to the admin once. */
    public record IssuedToken(Long id, String rawToken, Instant expiresAt) {

        @Override
        public String toString() {
            return "IssuedToken{id=" + id + ", expiresAt=" + expiresAt + "}";
        }
    }

    private final AccountTokenRepository tokens;
    private final TokenCodec codec;
    private final Clock clock;
    private final Duration invitationTtl;
    private final Duration resetTtl;
    private final Duration verificationTtl;

    /** Verification links live as long as reset links. */
    public AccountTokenService(AccountTokenRepository tokens, TokenCodec codec, Clock clock, Duration invitationTtl,
                               Duration resetTtl) {
        this(tokens, codec, clock, invitationTtl, resetTtl, resetTtl);
    }

    public AccountTokenService(AccountTokenRepository tokens, TokenCodec codec, Clock clock, Duration invitationTtl,
                               Duration resetTtl, Duration verificationTtl) {
        requireValidTtl(invitationTtl, "app.tokens.invitation-ttl", "APP_INVITATION_TTL");
        requireValidTtl(resetTtl, "app.tokens.reset-ttl", "APP_RESET_TTL");
        requireValidTtl(verificationTtl, "app.tokens.verification-ttl", "APP_VERIFICATION_TTL");
        this.tokens = tokens;
        this.codec = codec;
        this.clock = clock;
        this.invitationTtl = invitationTtl;
        this.resetTtl = resetTtl;
        this.verificationTtl = verificationTtl;
    }

    public IssuedToken issueInvitation(long createdBy, String label) {
        String cleanLabel = label == null || label.isBlank() ? null : label.strip();
        if (cleanLabel != null && cleanLabel.length() > MAX_LABEL_LENGTH) {
            throw new IllegalArgumentException("The label is longer than " + MAX_LABEL_LENGTH + " characters");
        }
        Instant now = clock.instant();
        Instant expiresAt = now.plus(invitationTtl);
        String raw = codec.newToken();
        AccountToken saved = tokens.save(
                AccountToken.invitation(TokenCodec.hash(raw), createdBy, cleanLabel, now, expiresAt));
        return new IssuedToken(saved.getId(), raw, expiresAt);
    }

    /**
     * Issues a password-reset link for one user. Who may be the target is the caller's decision; the
     * database only checks that the user exists. Earlier pending links are NOT revoked here: pair this
     * with {@link #revokePendingPasswordResets} in one transaction.
     */
    public IssuedToken issuePasswordReset(long createdBy, long targetUserId) {
        Instant now = clock.instant();
        Instant expiresAt = now.plus(resetTtl);
        String raw = codec.newToken();
        AccountToken saved = tokens.save(
                AccountToken.passwordReset(TokenCodec.hash(raw), targetUserId, createdBy, now, expiresAt));
        return new IssuedToken(saved.getId(), raw, expiresAt);
    }

    /**
     * Issues an email-verification link for the account's own address. Earlier pending links are NOT revoked
     * here: pair this with {@link #revokePendingVerifications} when they must stop working.
     */
    public IssuedToken issueEmailVerification(long userId) {
        Instant now = clock.instant();
        Instant expiresAt = now.plus(verificationTtl);
        String raw = codec.newToken();
        AccountToken saved = tokens.save(AccountToken.emailVerification(TokenCodec.hash(raw), userId, now, expiresAt));
        return new IssuedToken(saved.getId(), raw, expiresAt);
    }

    /** Revokes every pending verification link of the user; returns how many were revoked. */
    public int revokePendingVerifications(long userId) {
        return tokens.revokePendingVerifications(userId, clock.instant());
    }

    /** How many tokens of the purpose were issued for the user in the last {@code window}, in any state. */
    public long countIssuedWithin(long userId, TokenPurpose purpose, Duration window) {
        return tokens.countIssuedSince(userId, purpose, clock.instant().minus(window));
    }

    /** An invitation by id in any state (pending, used, revoked or expired); empty for another purpose or none. */
    public Optional<AccountToken> findInvitation(long id) {
        return findInvitations(List.of(id)).stream().findFirst();
    }

    /** The invitations with these ids in any state, in one query; ids of other purposes or of nothing are skipped. */
    public List<AccountToken> findInvitations(java.util.Collection<Long> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        return tokens.findByIdIn(ids).stream().filter(t -> t.getPurpose() == TokenPurpose.INVITATION).toList();
    }

    /** The latest 200 invitations in any state (pending, used, revoked or expired), newest first. */
    public List<AccountToken> recentInvitations() {
        return tokens.findTop200ByPurposeOrderByCreatedAtDescIdDesc(TokenPurpose.INVITATION);
    }

    /** Invitations that could still be redeemed, newest first. */
    public List<AccountToken> pendingInvitations() {
        return tokens.findPending(TokenPurpose.INVITATION, clock.instant());
    }

    /** How many invitations could still be redeemed (for the admin navigation). */
    public long pendingInvitationCount() {
        return tokens.countPending(TokenPurpose.INVITATION, clock.instant());
    }

    /** Password-reset links that could still be redeemed, newest first. */
    public List<AccountToken> pendingPasswordResets() {
        return tokens.findPending(TokenPurpose.PASSWORD_RESET, clock.instant());
    }

    /** Read-only validity check (for rendering a form); does not consume the token. */
    public boolean isRedeemable(String rawToken, TokenPurpose purpose) {
        return plausible(rawToken) && tokens.isRedeemable(TokenCodec.hash(rawToken), purpose, clock.instant());
    }

    /**
     * The account a redeemable password-reset token belongs to; empty when the token is unusable, of
     * another purpose, or has no target (an invitation). Read-only: the token is not consumed.
     */
    public Optional<Long> redeemableTarget(String rawToken, TokenPurpose purpose) {
        if (!isRedeemable(rawToken, purpose)) {
            return Optional.empty();
        }
        return tokens.findByTokenHash(TokenCodec.hash(rawToken)).map(AccountToken::getUserId);
    }

    /**
     * The stored token behind a raw one, whatever its state (used, revoked or expired included), for reading its
     * note or purpose. Empty when the raw value is implausible or unknown.
     */
    public Optional<AccountToken> find(String rawToken) {
        return plausible(rawToken) ? tokens.findByTokenHash(TokenCodec.hash(rawToken)) : Optional.empty();
    }

    /** True when this call consumed the token; false when it is unknown, used, revoked, expired or of another purpose. */
    public boolean redeem(String rawToken, TokenPurpose purpose) {
        if (!plausible(rawToken)) {
            return false;
        }
        int changed = tokens.redeem(TokenCodec.hash(rawToken), purpose, clock.instant());
        if (changed > 1) {
            throw new IllegalStateException("A token redemption changed " + changed + " rows");
        }
        return changed == 1;
    }

    /** Revokes a pending invitation; false when it was unknown, already used or already revoked. */
    public boolean revokeInvitation(long id) {
        return tokens.revokeInvitation(id, clock.instant()) == 1;
    }

    /** Revokes every pending reset link of the user; returns how many were revoked. */
    public int revokePendingPasswordResets(long userId) {
        return tokens.revokePendingResets(userId, clock.instant());
    }

    /** Revokes one pending reset link; false when it was unknown, already used or already revoked. */
    public boolean revokePasswordReset(long id) {
        return tokens.revokePasswordReset(id, clock.instant()) == 1;
    }

    /** Fail fast at startup: a link must live for a positive time, and never longer than {@link #MAX_TTL}. */
    private static void requireValidTtl(Duration ttl, String property, String env) {
        if (ttl == null || ttl.isZero() || ttl.isNegative()) {
            throw new IllegalStateException(property + " (" + env + ") must be a positive duration, "
                    + "for example 24h, and at most 48h");
        }
        if (ttl.compareTo(MAX_TTL) > 0) {
            throw new IllegalStateException(property + " (" + env + ") is longer than the maximum of 48 hours "
                    + "(48h). Links the admin hands out must not stay valid longer; use a value such as 24h or 48h "
                    + "(see deploy/README.md, section 13.11).");
        }
    }

    private static boolean plausible(String rawToken) {
        return rawToken != null && !rawToken.isBlank() && rawToken.length() <= MAX_RAW_LENGTH;
    }
}
