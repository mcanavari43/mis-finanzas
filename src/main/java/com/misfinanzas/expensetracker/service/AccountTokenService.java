package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.domain.AccountToken;
import com.misfinanzas.expensetracker.domain.TokenPurpose;
import com.misfinanzas.expensetracker.repository.AccountTokenRepository;
import com.misfinanzas.expensetracker.security.TokenCodec;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * Issues, checks, redeems and revokes account tokens. The raw token is
 * returned once by {@link #issueInvitation} and never stored or logged; the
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

    public AccountTokenService(AccountTokenRepository tokens, TokenCodec codec, Clock clock, Duration invitationTtl) {
        this.tokens = tokens;
        this.codec = codec;
        this.clock = clock;
        this.invitationTtl = invitationTtl;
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

    /** Read-only validity check (for rendering a form); does not consume the token. */
    public boolean isRedeemable(String rawToken, TokenPurpose purpose) {
        return plausible(rawToken) && tokens.isRedeemable(TokenCodec.hash(rawToken), purpose, clock.instant());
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

    private static boolean plausible(String rawToken) {
        return rawToken != null && !rawToken.isBlank() && rawToken.length() <= MAX_RAW_LENGTH;
    }
}
