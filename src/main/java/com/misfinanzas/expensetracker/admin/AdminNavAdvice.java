package com.misfinanzas.expensetracker.admin;

import com.misfinanzas.expensetracker.service.ContactRequestService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

/**
 * What every admin page's section tabs show: the number of contact requests not yet answered. The service is
 * looked up lazily, so web-layer test slices that load every controller advice need not provide it.
 */
@ControllerAdvice(assignableTypes = {AdminUserController.class, AdminInvitationController.class,
        AdminContactRequestController.class})
@Profile("!demo")
public class AdminNavAdvice {

    private final ObjectProvider<ContactRequestService> requests;

    public AdminNavAdvice(ObjectProvider<ContactRequestService> requests) {
        this.requests = requests;
    }

    @ModelAttribute("openRequests")
    public long openRequests() {
        ContactRequestService service = requests.getIfAvailable();
        return service == null ? 0 : service.openCount();
    }
}
