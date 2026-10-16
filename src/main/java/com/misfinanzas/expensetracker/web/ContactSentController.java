package com.misfinanzas.expensetracker.web;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * The thank-you page after the "Quiero usarla" form ({@code /contacto?sent}). It has no form, so like the landing
 * page it gets no CSRF token and opens no session (AppChromeAdvice). Absent in the demo, like the form.
 */
@Controller
@Profile("!demo")
public class ContactSentController {

    @GetMapping(path = ContactController.PATH, params = "sent")
    public String sent(Model model) {
        model.addAttribute("sent", true);
        return "contact";
    }
}
