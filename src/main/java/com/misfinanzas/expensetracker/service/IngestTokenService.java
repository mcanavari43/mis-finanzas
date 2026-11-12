package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.domain.IngestToken;
import com.misfinanzas.expensetracker.repository.IngestTokenLookupRepository;
import com.misfinanzas.expensetracker.repository.IngestTokenRepository;
import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.security.TokenCodec;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.NoSuchElementException;
import java.util.Optional;

/**
 * A user's ingest tokens: create (at most {@value #MAX_ACTIVE} active), list, revoke, and authenticate a presented
 * secret. The raw secret is returned once by {@link #create} and never stored or logged; the database only ever
 * sees its SHA-256.
 *
 * <p>{@link #create} runs under the owner's row lock, so two simultaneous creations cannot both pass the limit.
 */
public class IngestTokenService {

    static final int MAX_ACTIVE = 5;
    static final int MAX_LABEL_LENGTH = 60;
    /** The longest raw token worth hashing (a real one is 43 characters). */
    static final int MAX_RAW_LENGTH = 128;

    /** A freshly created token; {@code rawToken} is shown to its owner once. */
    public record Created(long id, String rawToken) {

        @Override
        public String toString() {
            return "Created{id=" + id + "}";
        }
    }

    private final IngestTokenRepository tokens;
    private final IngestTokenLookupRepository lookup;
    private final UserRepository users;
    private final TokenCodec codec;
    private final TransactionTemplate transaction;
    private final Clock clock;
    private final ZoneId defaultZone;

    public IngestTokenService(IngestTokenRepository tokens, IngestTokenLookupRepository lookup, UserRepository users,
                              TokenCodec codec, PlatformTransactionManager transactionManager, Clock clock,
                              ZoneId defaultZone) {
        this.tokens = tokens;
        this.lookup = lookup;
        this.users = users;
        this.codec = codec;
        this.transaction = new TransactionTemplate(transactionManager);
        this.clock = clock;
        this.defaultZone = defaultZone;
    }

    /**
     * Creates a token for the user. {@code lang} (es or it, else es) and {@code zone} (else the application
     * default) are a snapshot of the browser creating it: the ingest endpoint has no other way to know them.
     *
     * @throws IngestTokenRejectedException for a blank or over-long label, or when the user already has
     *                                      {@value #MAX_ACTIVE} active tokens
     */
    public Created create(long userId, String label, Locale lang, ZoneId zone) {
        String cleanLabel = label == null ? "" : label.strip();
        if (cleanLabel.isEmpty() || cleanLabel.length() > MAX_LABEL_LENGTH) {
            throw new IngestTokenRejectedException("settings.ingest.label.invalid");
        }
        String language = lang != null && "it".equals(lang.getLanguage()) ? "it" : "es";
        String zoneId = (zone == null ? defaultZone : zone).getId();
        String raw = codec.newToken();
        Instant now = clock.instant();
        IngestToken saved = transaction.execute(status -> {
            if (users.findForUpdateById(userId).isEmpty()) {
                throw new IngestTokenRejectedException("settings.ingest.notFound");
            }
            if (tokens.countByUserIdAndRevokedAtIsNull(userId) >= MAX_ACTIVE) {
                throw new IngestTokenRejectedException("settings.ingest.limit");
            }
            return tokens.save(new IngestToken(userId, TokenCodec.hash(raw), cleanLabel, language, zoneId, now));
        });
        return new Created(saved.getId(), raw);
    }

    /** Every token of the user, revoked ones included. */
    public List<IngestToken> all(long userId) {
        return tokens.listByUserId(userId);
    }

    /**
     * Revokes one of the user's tokens; revoking an already revoked one is a no-op.
     *
     * @throws NoSuchElementException when the id is unknown or belongs to someone else (a 404, like any other
     *                                foreign id)
     */
    public void revoke(long userId, long id) {
        if (tokens.findByIdAndUserId(id, userId).isEmpty()) {
            throw new NoSuchElementException("Ingest token not found: " + id);
        }
        tokens.revoke(id, userId, clock.instant());
    }

    /**
     * Resolves a presented secret to its owner and stamps the token as used. Empty for an unknown, revoked or
     * oversized secret and for a disabled owner.
     */
    public Optional<IngestIdentity> authenticate(String rawToken) {
        Optional<IngestIdentity> identity = identify(rawToken);
        identity.ifPresent(this::markUsed);
        return identity;
    }

    /**
     * Like {@link #authenticate} but read-only: it does not stamp the token. A caller that rate-limits the token
     * calls {@link #markUsed} only for the requests that pass the limit.
     */
    public Optional<IngestIdentity> identify(String rawToken) {
        if (rawToken == null || rawToken.isEmpty() || rawToken.length() > MAX_RAW_LENGTH) {
            return Optional.empty();
        }
        return lookup.findActiveByHash(TokenCodec.hash(rawToken)).map(token ->
                new IngestIdentity(token.getUserId(), token.getId(), Locale.forLanguageTag(token.getLang()),
                        zoneOf(token)));
    }

    /** Stamps the token of an identity as used now. */
    public void markUsed(IngestIdentity identity) {
        lookup.touch(identity.tokenId(), clock.instant());
    }

    /** The zone captured on the token; the default when it no longer parses (the tz database can change). */
    private ZoneId zoneOf(IngestToken token) {
        try {
            return ZoneId.of(token.getZoneId());
        } catch (DateTimeException e) {
            return defaultZone;
        }
    }
}
