package com.misfinanzas.expensetracker.admin;

import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.service.AccountTokenService;
import com.misfinanzas.expensetracker.service.ContactRequestService;
import com.misfinanzas.expensetracker.service.InvitationEmailService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

/**
 * What every admin page needs besides its own data: the section navigation (the number of contact requests not yet
 * answered, of invitations still pending and of accounts) and whether email is configured. All are looked up lazily, so web-layer test slices that load every controller advice
 * need not provide them.
 */
@ControllerAdvice(assignableTypes = {AdminOverviewController.class, AdminUserController.class,
        AdminInvitationController.class, AdminContactRequestController.class})
public class AdminNavAdvice {

    private final ObjectProvider<ContactRequestService> requests;
    private final ObjectProvider<UserRepository> users;
    private final ObjectProvider<AccountTokenService> tokens;
    private final ObjectProvider<InvitationEmailService> invitationEmails;

    public AdminNavAdvice(ObjectProvider<ContactRequestService> requests, ObjectProvider<UserRepository> users,
                          ObjectProvider<AccountTokenService> tokens,
                          ObjectProvider<InvitationEmailService> invitationEmails) {
        this.requests = requests;
        this.users = users;
        this.tokens = tokens;
        this.invitationEmails = invitationEmails;
    }

    /** Whether the link card offers "send by email": only when a mail server is configured. */
    @ModelAttribute("mailEnabled")
    public boolean mailEnabled() {
        InvitationEmailService service = invitationEmails.getIfAvailable();
        return service != null && service.enabled();
    }

    @ModelAttribute("openRequests")
    public long openRequests() {
        ContactRequestService service = requests.getIfAvailable();
        return service == null ? 0 : service.openCount();
    }

    @ModelAttribute("userCount")
    public long userCount() {
        UserRepository repository = users.getIfAvailable();
        return repository == null ? 0 : repository.count();
    }

    @ModelAttribute("pendingInvitations")
    public long pendingInvitations() {
        AccountTokenService service = tokens.getIfAvailable();
        return service == null ? 0 : service.pendingInvitationCount();
    }
}
