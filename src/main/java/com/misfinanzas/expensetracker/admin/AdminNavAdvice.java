package com.misfinanzas.expensetracker.admin;

import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.service.ContactRequestService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

/**
 * What every admin page's section navigation shows: the number of contact requests not yet answered and the
 * number of accounts. Both are looked up lazily, so web-layer test slices that load every controller advice
 * need not provide them.
 */
@ControllerAdvice(assignableTypes = {AdminUserController.class, AdminInvitationController.class,
        AdminContactRequestController.class})
@Profile("!demo")
public class AdminNavAdvice {

    private final ObjectProvider<ContactRequestService> requests;
    private final ObjectProvider<UserRepository> users;

    public AdminNavAdvice(ObjectProvider<ContactRequestService> requests, ObjectProvider<UserRepository> users) {
        this.requests = requests;
        this.users = users;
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
}
