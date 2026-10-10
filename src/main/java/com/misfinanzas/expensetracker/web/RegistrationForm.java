package com.misfinanzas.expensetracker.web;

/**
 * Form-backing bean for the registration page. The passwords and the invitation
 * token are excluded from {@link #toString()} so they cannot reach a log line
 * through a binding result or a debug print.
 */
public class RegistrationForm {

    private String token;
    private String email;
    private String password;
    private String confirmPassword;

    public String getToken() {
        return token;
    }

    public void setToken(String token) {
        this.token = token;
    }

    public String getEmail() {
        return email;
    }

    public void setEmail(String email) {
        this.email = email;
    }

    public String getPassword() {
        return password;
    }

    public void setPassword(String password) {
        this.password = password;
    }

    public String getConfirmPassword() {
        return confirmPassword;
    }

    public void setConfirmPassword(String confirmPassword) {
        this.confirmPassword = confirmPassword;
    }

    @Override
    public String toString() {
        return "RegistrationForm{email=" + email + "}";
    }
}
