package com.misfinanzas.expensetracker.admin;

import com.misfinanzas.expensetracker.domain.AccountAudit;
import com.misfinanzas.expensetracker.domain.AccountToken;
import com.misfinanzas.expensetracker.domain.AuditAction;
import com.misfinanzas.expensetracker.domain.User;
import com.misfinanzas.expensetracker.domain.UserRole;
import com.misfinanzas.expensetracker.repository.AccountAuditRepository;
import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.security.SessionRevoker;
import com.misfinanzas.expensetracker.service.AccountTokenService;
import com.misfinanzas.expensetracker.service.AccountTokenService.IssuedToken;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * What an administrator may do to accounts: list them, enable and disable them, hand out
 * invitation links and password-reset links, and revoke pending links. It deliberately knows
 * nothing about anyone's transactions, categories or budgets ({@code AdminIsolationArchTest}
 * enforces that this package depends only on the account types).
 *
 * <p>Links are built from the configured public base URL ({@code app.public-base-url}), never from the
 * request's Host header, so a forged Host cannot point an invitation at another site. The raw
 * link exists in the {@link IssuedLink} returned by the call that creates it and nowhere else: the
 * database holds only a hash, the listings carry no link, and nothing here is logged.
 */
public class AdminAccountService {

    static final String REGISTER_PATH = "/register";
    static final String RESET_PATH = "/reset";

    /** A link shown to the admin once; {@code url} contains the raw token and is kept out of {@link #toString()}. */
    public record IssuedLink(Long id, String url, Instant expiresAt) {

        @Override
        public String toString() {
            return "IssuedLink{id=" + id + ", expiresAt=" + expiresAt + "}";
        }
    }

    /** The account details an admin may see: never a password hash and never anything financial. */
    public record UserView(long id, String email, UserRole role, boolean enabled, Instant createdAt,
                           Instant lastLoginAt) {
    }

    public record InvitationView(long id, String label, Instant createdAt, Instant expiresAt) {
    }

    /** One line of the Activity list: who did what to whom and when. No token or link is ever recorded. */
    public record ActivityView(String actorEmail, String targetEmail, AuditAction action, Instant createdAt) {
    }

    public record ResetView(long id, String userEmail, Instant createdAt, Instant expiresAt) {
    }

    private final UserRepository users;
    private final AccountTokenService tokens;
    private final AccountAuditRepository audit;
    private final SessionRevoker sessionRevoker;
    private final TransactionTemplate transaction;
    private final Clock clock;
    private final String baseUrl;

    public AdminAccountService(UserRepository users, AccountTokenService tokens, AccountAuditRepository audit,
                               SessionRevoker sessionRevoker, PlatformTransactionManager transactionManager,
                               Clock clock, String publicBaseUrl, boolean requireHttps) {
        this.users = users;
        this.tokens = tokens;
        this.audit = audit;
        this.clock = clock;
        this.sessionRevoker = sessionRevoker;
        this.transaction = new TransactionTemplate(transactionManager);
        this.baseUrl = normalizeBaseUrl(publicBaseUrl, requireHttps);
    }

    /**
     * An absolute URL without credentials, query or fragment; a trailing slash is dropped. It must be
     * https, except that plain http is tolerated for a loopback host (a local run) unless
     * {@code requireHttps} (the prod profile). The value is never echoed in a message.
     */
    static String normalizeBaseUrl(String configured, boolean requireHttps) {
        if (configured == null || configured.isBlank()) {
            throw new IllegalStateException("app.public-base-url (APP_PUBLIC_BASE_URL) is not set. The admin panel "
                    + "builds invitation and reset links from the public address of this instance, for example "
                    + "APP_PUBLIC_BASE_URL=https://finanzas.example.org in the instance's .env file "
                    + "(see deploy/README.md, section 13.11). For a local run use http://localhost:<port>.");
        }
        String message = "app.public-base-url must be an absolute http or https URL (for example "
                + "https://finanzas.example.org) without credentials, query or fragment";
        URI uri;
        try {
            uri = new URI(configured.strip());
        } catch (URISyntaxException e) {
            throw new IllegalStateException(message);
        }
        boolean https = "https".equalsIgnoreCase(uri.getScheme());
        boolean http = "http".equalsIgnoreCase(uri.getScheme());
        if (!(https || http) || uri.getHost() == null || uri.getUserInfo() != null || uri.getRawQuery() != null
                || uri.getRawFragment() != null) {
            throw new IllegalStateException(message);
        }
        if (!https && (requireHttps || !isLoopback(uri.getHost()))) {
            throw new IllegalStateException("app.public-base-url must use https: plain http is accepted only for "
                    + "localhost, and not at all under the prod profile (see deploy/README.md, section 13.11)");
        }
        String normalized = uri.toString();
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }

    /** localhost, 127.x.x.x or [::1] only: a name that merely starts like one (localhost.evil.com) is not. */
    private static boolean isLoopback(String host) {
        String name = host.toLowerCase(java.util.Locale.ROOT);
        return name.equals("localhost") || name.equals("[::1]") || name.matches("127(\\.\\d{1,3}){3}");
    }

    public List<UserView> listUsers() {
        return users.findAll(Sort.by("id")).stream()
                .map(user -> new UserView(user.getId(), user.getEmail(), user.getRole(), user.isEnabled(),
                        user.getCreatedAt(), user.getLastLoginAt()))
                .toList();
    }

    /**
     * Enables or disables an account. Disabling also kills the account's sessions and remember-me
     * tokens (after the change is committed). The last enabled admin cannot be disabled, by anyone,
     * itself included: the check runs under a row lock on the enabled admins, so two admins disabling
     * each other at the same time cannot both succeed.
     *
     * @throws NoSuchElementException if there is no such account
     * @throws AdminRejectedException {@code admin.error.lastAdmin}
     */
    public void setEnabled(long adminId, long userId, boolean enabled) {
        String email = transaction.execute(status -> {
            User target = users.findById(userId).orElseThrow(() -> new NoSuchElementException("No such account"));
            if (!enabled && target.getRole() == UserRole.ADMIN) {
                List<User> enabledAdmins = users.findByRoleAndEnabledTrueOrderByIdAsc(UserRole.ADMIN);
                boolean targetIsEnabledAdmin = enabledAdmins.stream().anyMatch(admin -> admin.getId().equals(userId));
                if (targetIsEnabledAdmin && enabledAdmins.size() == 1) {
                    throw new AdminRejectedException("admin.error.lastAdmin");
                }
            }
            String targetEmail = target.getEmail();
            users.updateEnabled(userId, enabled);
            record(adminId, userId, enabled ? AuditAction.USER_ENABLED : AuditAction.USER_DISABLED);
            return targetEmail;
        });
        if (!enabled) {
            sessionRevoker.revokeAll(userId, email, null);
        }
    }

    // ---- invitations ----------------------------------------------------------------------

    /** Creates an invitation; the returned link is the only time its raw token is available. */
    public IssuedLink issueInvitation(long adminId, String label) {
        IssuedToken issued = transaction.execute(status -> {
            IssuedToken token = tokens.issueInvitation(adminId, label);
            record(adminId, null, AuditAction.INVITATION_ISSUED);
            return token;
        });
        return link(issued, REGISTER_PATH);
    }

    public List<InvitationView> pendingInvitations() {
        return tokens.pendingInvitations().stream()
                .map(token -> new InvitationView(token.getId(), token.getLabel(), token.getCreatedAt(),
                        token.getExpiresAt()))
                .toList();
    }

    /** False when the invitation is unknown, already used or already revoked. */
    public boolean revokeInvitation(long adminId, long invitationId) {
        return Boolean.TRUE.equals(transaction.execute(status -> {
            boolean revoked = tokens.revokeInvitation(invitationId);
            if (revoked) {
                record(adminId, null, AuditAction.INVITATION_REVOKED);
            }
            return revoked;
        }));
    }

    /**
     * Replaces a pending invitation by a new one with the same note: the old link is revoked (only if it
     * is still pending) and, only if that revoke succeeded, a new one is issued, all in one transaction.
     * The audit trail gets INVITATION_REVOKED and INVITATION_ISSUED. Empty when the invitation is
     * unknown, used, revoked or expired; then nothing is changed. The returned link is the only time the
     * new raw token is available.
     */
    public Optional<IssuedLink> regenerateInvitation(long adminId, long invitationId) {
        IssuedToken issued = transaction.execute(status -> {
            AccountToken pending = tokens.pendingInvitations().stream()
                    .filter(token -> token.getId().equals(invitationId)).findFirst().orElse(null);
            if (pending == null || !tokens.revokeInvitation(invitationId)) {
                return null;
            }
            record(adminId, null, AuditAction.INVITATION_REVOKED);
            IssuedToken token = tokens.issueInvitation(adminId, pending.getLabel());
            record(adminId, null, AuditAction.INVITATION_ISSUED);
            return token;
        });
        return Optional.ofNullable(issued).map(token -> link(token, REGISTER_PATH));
    }

    // ---- password-reset links -------------------------------------------------------------

    /**
     * Creates a reset link for a NORMAL user (role USER), revoking that user's earlier pending links
     * in the same transaction. Never for another admin and never for oneself.
     *
     * @throws NoSuchElementException if there is no such account
     * @throws AdminRejectedException {@code admin.error.resetNotAllowed}
     */
    public IssuedLink issuePasswordReset(long adminId, long targetUserId) {
        IssuedToken issued = transaction.execute(status -> {
            User target = users.findById(targetUserId)
                    .orElseThrow(() -> new NoSuchElementException("No such account"));
            requireResettable(adminId, target);
            tokens.revokePendingPasswordResets(targetUserId);
            IssuedToken token = tokens.issuePasswordReset(adminId, targetUserId);
            record(adminId, targetUserId, AuditAction.RESET_ISSUED);
            return token;
        });
        return link(issued, RESET_PATH);
    }

    /**
     * Replaces a pending reset link by a new one for the same user: the old link is revoked (only if it
     * is still pending) and, only if that revoke succeeded, a new one is issued, all in one transaction.
     * The same rules as {@link #issuePasswordReset} apply to the user. Audited as RESET_REVOKED then
     * RESET_ISSUED. Empty when the link is unknown, used, revoked or expired; then nothing is changed.
     *
     * @throws AdminRejectedException {@code admin.error.resetNotAllowed} or {@code admin.error.resetDisabled};
     *                                the old link then stays pending
     */
    public Optional<IssuedLink> regeneratePasswordReset(long adminId, long resetId) {
        IssuedToken issued = transaction.execute(status -> {
            Long targetUserId = tokens.pendingPasswordResets().stream()
                    .filter(token -> token.getId().equals(resetId)).map(AccountToken::getUserId).findFirst()
                    .orElse(null);
            if (targetUserId == null) {
                return null;
            }
            User target = users.findById(targetUserId).orElse(null);
            if (target == null) {
                return null;
            }
            requireResettable(adminId, target);
            if (!tokens.revokePasswordReset(resetId)) {
                return null;
            }
            record(adminId, targetUserId, AuditAction.RESET_REVOKED);
            IssuedToken token = tokens.issuePasswordReset(adminId, targetUserId);
            record(adminId, targetUserId, AuditAction.RESET_ISSUED);
            return token;
        });
        return Optional.ofNullable(issued).map(token -> link(token, RESET_PATH));
    }

    private static void requireResettable(long adminId, User target) {
        if (target.getRole() != UserRole.USER || target.getId() == adminId) {
            throw new AdminRejectedException("admin.error.resetNotAllowed");
        }
        if (!target.isEnabled()) {
            throw new AdminRejectedException("admin.error.resetDisabled");
        }
    }

    public List<ResetView> pendingPasswordResets() {
        List<AccountToken> pending = tokens.pendingPasswordResets();
        Map<Long, String> emails = new HashMap<>();
        users.findAllById(pending.stream().map(AccountToken::getUserId).distinct().toList())
                .forEach(user -> emails.put(user.getId(), user.getEmail()));
        return pending.stream()
                .map(token -> new ResetView(token.getId(), emails.get(token.getUserId()), token.getCreatedAt(),
                        token.getExpiresAt()))
                .toList();
    }

    /** False when the link is unknown, already used or already revoked. */
    public boolean revokePasswordReset(long adminId, long resetId) {
        return Boolean.TRUE.equals(transaction.execute(status -> {
            // The target comes from the pending list: only a pending link can be revoked anyway.
            Long target = tokens.pendingPasswordResets().stream().filter(token -> token.getId().equals(resetId))
                    .map(AccountToken::getUserId).findFirst().orElse(null);
            boolean revoked = tokens.revokePasswordReset(resetId);
            if (revoked) {
                record(adminId, target, AuditAction.RESET_REVOKED);
            }
            return revoked;
        }));
    }

    // ---- activity -------------------------------------------------------------------------

    private static final int MAX_SEARCH_LENGTH = 254;
    private static final int ACTIVITY_LIMIT = 50;

    private static String escapeLike(String value) {
        return value.replace("!", "!!").replace("%", "!%").replace("_", "!_");
    }

    /** The latest 50 audited actions, newest first, with the emails of actor and target. */
    public List<ActivityView> recentActivity() {
        return recentActivity(null);
    }

    /**
     * The same list narrowed by {@code query}: all digits is an account id (actor or target), anything else a
     * case-insensitive email fragment of the actor or the target. Blank keeps the full list. The input is
     * trimmed and cut to {@value #MAX_SEARCH_LENGTH} characters, and {@code %} and {@code _} match literally.
     */
    public List<ActivityView> recentActivity(String query) {
        String term = query == null ? "" : query.strip();
        if (term.length() > MAX_SEARCH_LENGTH) {
            term = term.substring(0, MAX_SEARCH_LENGTH);
        }
        Pageable page = PageRequest.of(0, ACTIVITY_LIMIT);
        List<AccountAudit> latest;
        if (term.isEmpty()) {
            latest = audit.findTop50ByOrderByCreatedAtDescIdDesc();
        } else if (term.chars().allMatch(c -> c >= '0' && c <= '9')) {
            latest = term.length() > 18 ? List.of() : audit.searchByUserId(Long.parseLong(term), page);
        } else {
            latest = audit.searchByEmail("%" + escapeLike(term.toLowerCase(Locale.ROOT)) + "%", page);
        }
        Map<Long, String> emails = new HashMap<>();
        List<Long> ids = latest.stream()
                .flatMap(entry -> Stream.of(entry.getActorUserId(), entry.getTargetUserId()))
                .filter(Objects::nonNull).distinct().toList();
        users.findAllById(ids).forEach(user -> emails.put(user.getId(), user.getEmail()));
        return latest.stream()
                .map(entry -> new ActivityView(emails.get(entry.getActorUserId()),
                        entry.getTargetUserId() == null ? null : emails.get(entry.getTargetUserId()),
                        entry.getAction(), entry.getCreatedAt()))
                .toList();
    }

    private void record(long adminId, Long targetUserId, AuditAction action) {
        audit.save(new AccountAudit(adminId, targetUserId, action, clock.instant()));
    }

    private IssuedLink link(IssuedToken issued, String path) {
        return new IssuedLink(issued.id(), baseUrl + path + "?token=" + issued.rawToken(), issued.expiresAt());
    }
}
