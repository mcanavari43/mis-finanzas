package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.security.LoginEmailMemory;
import com.misfinanzas.expensetracker.security.LoginThrottleFilter;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * The login page. Spring Security handles the POST; this only renders the form
 * (and its generic error, sign-in-paused or signed-out notice), prefilling the email
 * typed in the last failed attempt once. It does not exist in the demo.
 */
@Controller
@Profile("!demo")
public class LoginController {

    @GetMapping("/login")
    public String login(Model model, HttpServletRequest request) {
        // Minutes shown in the "sign-in paused" notice, taken from the throttle so they cannot drift.
        model.addAttribute("lockMinutes", LoginThrottleFilter.WINDOW.toMinutes());
        model.addAttribute("typedEmail", LoginEmailMemory.recall(request));
        return "login";
    }
}
