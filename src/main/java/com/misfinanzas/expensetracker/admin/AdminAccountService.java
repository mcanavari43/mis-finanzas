package com.misfinanzas.expensetracker.admin;

import com.misfinanzas.expensetracker.domain.AccountAudit;
import com.misfinanzas.expensetracker.domain.AccountToken;
import com.misfinanzas.expensetracker.domain.AuditAction;
import com.misfinanzas.expensetracker.domain.TokenPurpose;
import com.misfinanzas.expensetracker.domain.User;
import com.misfinanzas.expensetracker.domain.UserRole;
import com.misfinanzas.expensetracker.repository.AccountAuditRepository;
import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.security.SessionRevoker;
import com.misfinanzas.expensetracker.service.AccountAuditRecorder;
import com.misfinanzas.expensetracker.service.AccountTokenService;
import com.misfinanzas.expensetracker.service.AccountTokenService.IssuedToken;
import com.misfinanzas.expensetracker.service.ContactRequestService;
import com.misfinanzas.expensetracker.service.PublicBaseUrl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.ArrayList;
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

    /**
     * An invitation as the admin sees it: its private note and when it was created, expires, was used (the person
     * registered) or was revoked. Never the link or its hash.
     */
    public record InvitationView(long id, String label, Instant createdAt, Instant expiresAt, Instant usedAt,
                                 Instant revokedAt) {

        static InvitationView of(AccountToken token) {
            return new InvitationView(token.getId(), token.getLabel(), token.getCreatedAt(), token.getExpiresAt(),
                    token.getUsedAt(), token.getRevokedAt());
        }
    }

    /**
     * One line of the Activity list: who did what to whom and when. The entry's {@code detail} is a reference (see
     * {@link AccountAuditRecorder}); {@code name} is what it points to, read from the live row when the page is built
     * (the invitation's note or the requester's name), and {@code gone} says the row no longer exists. No token or
     * link is ever recorded. {@code actorEmail} is null for a visitor with no account (a contact request).
     */
    public record ActivityView(String actorEmail, String targetEmail, AuditAction action, String detail, String name,
                               boolean gone, Instant createdAt) {

        /** The name the sentence is about; null when the row has no name (an invitation without a note) or is gone. */
        public String subject() {
            return name;
        }

        /**
         * The message key of the sentence for this entry: the full sentence when the name is known, {@code .nolabel}
         * for an invitation without a note, {@code .gone} when the row was deleted. An entry without a usable
         * reference (an event from before references were recorded) falls back to the plain action title.
         */
        public String textKey() {
            String plain = "admin.activity.action." + action.name();
            String text = "admin.activity.text." + action.name();
            return switch (action) {
                case RESET_USED -> text;
                case INVITATION_ISSUED, INVITATION_REVOKED, INVITATION_USED, REQUEST_RECEIVED, INVITATION_SHARED -> {
                    if (AccountAuditRecorder.parse(detail).isEmpty()) {
                        yield plain;
                    }
                    yield gone ? text + ".gone" : name == null ? text + ".nolabel" : text;
                }
                default -> plain;
            };
        }

        /** The message key of the "how it was shared" phrase; {@code none} (empty text) for every other entry. */
        public String channelKey() {
            String channel = AccountAuditRecorder.parse(detail).map(AccountAuditRecorder.Reference::channel)
                    .orElse(null);
            boolean known = channel != null && ShareChannel.parse(channel).isPresent();
            return "admin.activity.channel." + (known && action == AuditAction.INVITATION_SHARED ? channel : "none");
        }
    }

    /** A pending reset link: whose it is ({@code userId}, {@code userEmail}) and when it was made and expires. */
    public record ResetView(long id, long userId, String userEmail, Instant createdAt, Instant expiresAt) {
    }

    private final UserRepository users;
    private final AccountTokenService tokens;
    private final AccountAuditRepository audit;
    private final AccountAuditRecorder recorder;
    private final ContactRequestService contactRequests;
    private final SessionRevoker sessionRevoker;
    private final TransactionTemplate transaction;
    private final PublicBaseUrl baseUrl;

    public AdminAccountService(UserRepository users, AccountTokenService tokens, AccountAuditRepository audit,
                               AccountAuditRecorder recorder, ContactRequestService contactRequests,
                               SessionRevoker sessionRevoker, PlatformTransactionManager transactionManager,
                               String publicBaseUrl, boolean requireHttps) {
        this.users = users;
        this.tokens = tokens;
        this.audit = audit;
        this.recorder = recorder;
        this.contactRequests = contactRequests;
        this.sessionRevoker = sessionRevoker;
        this.transaction = new TransactionTemplate(transactionManager);
        this.baseUrl = PublicBaseUrl.of(publicBaseUrl, requireHttps);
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
            record(adminId, null, AuditAction.INVITATION_ISSUED, AccountAuditRecorder.invitationRef(token.id()));
            return token;
        });
        return link(issued, REGISTER_PATH);
    }

    public List<InvitationView> pendingInvitations() {
        return tokens.pendingInvitations().stream().map(InvitationView::of).toList();
    }

    /** The latest 200 invitations in any state, newest first: the history behind the pending ones. */
    public List<InvitationView> recentInvitations() {
        return tokens.recentInvitations().stream().map(InvitationView::of).toList();
    }

    /** One invitation in any state; empty when there is none (or the id is another kind of link). */
    public Optional<InvitationView> invitation(long invitationId) {
        return tokens.findInvitation(invitationId).map(InvitationView::of);
    }

    /** False when the invitation is unknown, already used or already revoked. */
    public boolean revokeInvitation(long adminId, long invitationId) {
        return Boolean.TRUE.equals(transaction.execute(status -> {
            boolean revoked = tokens.revokeInvitation(invitationId);
            if (revoked) {
                record(adminId, null, AuditAction.INVITATION_REVOKED, AccountAuditRecorder.invitationRef(invitationId));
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
            record(adminId, null, AuditAction.INVITATION_REVOKED, AccountAuditRecorder.invitationRef(invitationId));
            IssuedToken token = tokens.issueInvitation(adminId, pending.getLabel());
            record(adminId, null, AuditAction.INVITATION_ISSUED, AccountAuditRecorder.invitationRef(token.id()));
            return token;
        });
        return Optional.ofNullable(issued).map(token -> link(token, REGISTER_PATH));
    }

    /**
     * The link of a pending invitation, when {@code url} really is that invitation's link: this instance's register
     * address with the invitation's own token, and the invitation still pending. Used to email the link the admin
     * is looking at, which the database cannot give back (it holds only a hash). Empty for anything else, so a
     * crafted request cannot make the panel email an arbitrary text or the link of another kind.
     */
    public Optional<IssuedLink> pendingInvitationLink(long invitationId, String url) {
        String prefix = baseUrl.link(REGISTER_PATH, "");
        if (url == null || !url.startsWith(prefix)) {
            return Optional.empty();
        }
        String rawToken = url.substring(prefix.length());
        return tokens.find(rawToken)
                .filter(token -> token.getId().equals(invitationId) && token.getPurpose() == TokenPurpose.INVITATION)
                .filter(token -> tokens.isRedeemable(rawToken, TokenPurpose.INVITATION))
                .map(token -> new IssuedLink(token.getId(), url, token.getExpiresAt()));
    }

    /** What {@link #recordInvitationShared} did. */
    public enum ShareOutcome {
        RECORDED,
        /** No such invitation (or the id belongs to another kind of link). */
        NOT_FOUND,
        /** The invitation exists but is used, revoked or expired: there is nothing left to share. */
        NOT_PENDING
    }

    /**
     * Records that the admin handed a pending invitation on through {@code channel}; the entry's detail is a
     * reference to the invitation plus the channel. Nothing about the link itself is read or stored (only the hash
     * exists).
     */
    public ShareOutcome recordInvitationShared(long adminId, long invitationId, ShareChannel channel) {
        if (tokens.findInvitation(invitationId).isEmpty()) {
            return ShareOutcome.NOT_FOUND;
        }
        if (tokens.pendingInvitations().stream().noneMatch(token -> token.getId().equals(invitationId))) {
            return ShareOutcome.NOT_PENDING;
        }
        recorder.record(adminId, null, AuditAction.INVITATION_SHARED,
                AccountAuditRecorder.sharedRef(invitationId, channel.name()));
        return ShareOutcome.RECORDED;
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
                .map(token -> new ResetView(token.getId(), token.getUserId(), emails.get(token.getUserId()),
                        token.getCreatedAt(), token.getExpiresAt()))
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
    private static final int HISTORY_LIMIT = 10;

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
        return views(latest);
    }

    /** The newest {@code limit} audited actions (at most 50), newest first, rendered like {@link #recentActivity()}. */
    public List<ActivityView> latestActivity(int limit) {
        List<AccountAudit> latest = audit.findTop50ByOrderByCreatedAtDescIdDesc();
        return views(latest.subList(0, Math.max(0, Math.min(limit, latest.size()))));
    }

    /**
     * The history of one account for its detail panel: the latest {@value #HISTORY_LIMIT} audited actions where it
     * is the actor or the target, newest first, rendered like {@link #recentActivity()}.
     */
    public List<ActivityView> userHistory(long userId) {
        return views(audit.searchByUserId(userId, PageRequest.of(0, HISTORY_LIMIT)));
    }

    private List<ActivityView> views(List<AccountAudit> latest) {
        Map<Long, String> emails = new HashMap<>();
        List<Long> ids = latest.stream()
                .flatMap(entry -> Stream.of(entry.getActorUserId(), entry.getTargetUserId()))
                .filter(Objects::nonNull).distinct().toList();
        users.findAllById(ids).forEach(user -> emails.put(user.getId(), user.getEmail()));
        return withNames(latest, emails);
    }

    /**
     * Resolves what the details point to with one query per kind (at most 50 entries per page), so the page never
     * runs a query per row. A name is read from the live row: when it is gone the entry says so instead.
     */
    private List<ActivityView> withNames(List<AccountAudit> latest, Map<Long, String> emails) {
        List<Long> invitationIds = new ArrayList<>();
        List<Long> requestIds = new ArrayList<>();
        for (AccountAudit entry : latest) {
            AccountAuditRecorder.parse(entry.getDetail()).ifPresent(ref -> (ref.isRequest() ? requestIds : invitationIds)
                    .add(ref.id()));
        }
        Map<Long, String> notes = new HashMap<>();
        tokens.findInvitations(invitationIds.stream().distinct().toList())
                .forEach(invitation -> notes.put(invitation.getId(), invitation.getLabel()));
        Map<Long, String> names = contactRequests.namesOf(requestIds.stream().distinct().toList());
        return latest.stream().map(entry -> {
            var ref = AccountAuditRecorder.parse(entry.getDetail());
            String name = null;
            boolean gone = false;
            if (ref.isPresent() && ref.get().isRequest()) {
                name = names.get(ref.get().id());
                gone = name == null;
            } else if (ref.isPresent()) {
                gone = !notes.containsKey(ref.get().id());
                name = notes.get(ref.get().id());
            }
            return new ActivityView(emails.get(entry.getActorUserId()),
                    entry.getTargetUserId() == null ? null : emails.get(entry.getTargetUserId()), entry.getAction(),
                    entry.getDetail(), name, gone, entry.getCreatedAt());
        }).toList();
    }

    private void record(long adminId, Long targetUserId, AuditAction action) {
        recorder.record(adminId, targetUserId, action);
    }

    private void record(long adminId, Long targetUserId, AuditAction action, String detail) {
        recorder.record(adminId, targetUserId, action, detail);
    }

    private IssuedLink link(IssuedToken issued, String path) {
        return new IssuedLink(issued.id(), baseUrl.link(path, issued.rawToken()), issued.expiresAt());
    }
}
