package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.security.LoginThrottleFilter;
import org.junit.jupiter.api.Test;
import org.springframework.ui.ExtendedModelMap;

import static org.assertj.core.api.Assertions.assertThat;

class LoginControllerTest {

    @Test
    void theLockedNoticeGetsItsWaitFromTheThrottleWindow() {
        ExtendedModelMap model = new ExtendedModelMap();

        String view = new LoginController().login(model);

        assertThat(view).isEqualTo("login");
        assertThat(model.get("lockMinutes")).isEqualTo(LoginThrottleFilter.WINDOW.toMinutes());
    }
}
