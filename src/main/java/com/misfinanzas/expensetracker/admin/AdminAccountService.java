package com.misfinanzas.expensetracker.admin;

import com.misfinanzas.expensetracker.domain.AccountToken;
import com.misfinanzas.expensetracker.domain.User;
import com.misfinanzas.expensetracker.domain.UserRole;
import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.security.SessionRevoker;
import com.misfinanzas.expensetracker.service.AccountTokenService;
import com.misfinanzas.expensetracker.service.AccountTokenService.IssuedToken;
import org.springframework.data.domain.Sort;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;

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

    public record ResetView(long id, String userEmail, Instant createdAt, Instant expiresAt) {
    }

    private final UserRepository users;
    private final AccountTokenService tokens;
    private final SessionRevoker sessionRevoker;
    private final TransactionTemplate transaction;
    private final String baseUrl;

    public AdminAccountService(UserRepository users, AccountTokenService tokens, SessionRevoker sessionRevoker,
                               PlatformTransactionManager transactionManager, String publicBaseUrl) {
        this.users = users;
        this.tokens = tokens;
        this.sessionRevoker = sessionRevoker;
        this.transaction = new TransactionTemplate(transactionManager);
        this.baseUrl = normalizeBaseUrl(publicBaseUrl);
    }

    /** An absolute http(s) URL without credentials, query or fragment; a trailing slash is dropped. */
    static String normalizeBaseUrl(String configured) {
        String message = "app.public-base-url must be an absolute http or https URL (for example "
                + "https://finanzas.example.org) without credentials, query or fragment";
        if (configured == null || configured.isBlank()) {
            throw new IllegalStateException(message);
        }
        URI uri;
        try {
            uri = new URI(configured.strip());
        } catch (URISyntaxException e) {
            throw new IllegalStateException(message);
        }
        boolean web = "http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme());
        if (!web || uri.getHost() == null || uri.getUserInfo() != null || uri.getRawQuery() != null
                || uri.getRawFragment() != null) {
            throw new IllegalStateException(message);
        }
        String normalized = uri.toString();
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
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
    public void setEnabled(long userId, boolean enabled) {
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
            return targetEmail;
        });
        if (!enabled) {
            sessionRevoker.revokeAll(userId, email, null);
        }
    }

    // ---- invitations ----------------------------------------------------------------------

    /** Creates an invitation; the returned link is the only time its raw token is available. */
    public IssuedLink issueInvitation(long adminId, String label) {
        return link(tokens.issueInvitation(adminId, label), REGISTER_PATH);
    }

    public List<InvitationView> pendingInvitations() {
        return tokens.pendingInvitations().stream()
                .map(token -> new InvitationView(token.getId(), token.getLabel(), token.getCreatedAt(),
                        token.getExpiresAt()))
                .toList();
    }

    /** False when the invitation is unknown, already used or already revoked. */
    public boolean revokeInvitation(long invitationId) {
        return tokens.revokeInvitation(invitationId);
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
            if (target.getRole() != UserRole.USER || targetUserId == adminId) {
                throw new AdminRejectedException("admin.error.resetNotAllowed");
            }
            tokens.revokePendingPasswordResets(targetUserId);
            return tokens.issuePasswordReset(adminId, targetUserId);
        });
        return link(issued, RESET_PATH);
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
    public boolean revokePasswordReset(long resetId) {
        return tokens.revokePasswordReset(resetId);
    }

    private IssuedLink link(IssuedToken issued, String path) {
        return new IssuedLink(issued.id(), baseUrl + path + "?token=" + issued.rawToken(), issued.expiresAt());
    }
}
