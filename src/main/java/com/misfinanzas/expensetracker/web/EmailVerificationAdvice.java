package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.security.AppUserPrincipal;
import com.misfinanzas.expensetracker.service.EmailVerificationService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

/**
 * Tells the dashboard and the settings page whether to show the "verify your email" banner (issue #183). Limited
 * to those two pages, like the admin-reset notice, so other pages pay no query.
 */
@ControllerAdvice(assignableTypes = {DashboardController.class, SettingsController.class})
public class EmailVerificationAdvice {

    /** Optional so web slice tests of these controllers need not provide it; absent means no banner. */
    private final ObjectProvider<EmailVerificationService> verification;

    public EmailVerificationAdvice(ObjectProvider<EmailVerificationService> verification) {
        this.verification = verification;
    }

    @ModelAttribute("emailUnverified")
    public boolean emailUnverified(@AuthenticationPrincipal AppUserPrincipal principal) {
        EmailVerificationService service = verification.getIfAvailable();
        return principal != null && service != null && service.isUnverified(principal.getUserId());
    }
}
