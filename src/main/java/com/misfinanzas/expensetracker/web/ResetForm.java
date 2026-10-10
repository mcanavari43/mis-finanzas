package com.misfinanzas.expensetracker.web;

/**
 * Form-backing bean for the password-reset page. The passwords and the reset
 * token are excluded from {@link #toString()} so they cannot reach a log line
 * through a binding result or a debug print.
 */
public class ResetForm {

    private String token;
    private String password;
    private String confirmPassword;

    public String getToken() {
        return token;
    }

    public void setToken(String token) {
        this.token = token;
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
        return "ResetForm{}";
    }
}
