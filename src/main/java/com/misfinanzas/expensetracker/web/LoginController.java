package com.misfinanzas.expensetracker.web;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * The login page. Spring Security handles the POST; this only renders the form
 * (and its generic error or signed-out notice). It does not exist in the demo.
 */
@Controller
@Profile("!demo")
public class LoginController {

    @GetMapping("/login")
    public String login() {
        return "login";
    }
}
