package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.security.LoginEmailMemory;
import com.misfinanzas.expensetracker.security.LoginThrottleFilter;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.context.MessageSourceAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.ui.ExtendedModelMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

@WebMvcTest(LoginController.class)
@AutoConfigureMockMvc(addFilters = false)
@ImportAutoConfiguration(MessageSourceAutoConfiguration.class)
class LoginControllerTest {

    private static final String EMAIL_INPUT = "<input id=\"email\"";

    @Autowired
    private MockMvc mockMvc;

    private String page(String path, MockHttpSession session) throws Exception {
        return mockMvc.perform(get(path).session(session)).andReturn().getResponse().getContentAsString();
    }

    private static String tag(String html, String startsWith) {
        int start = html.indexOf(startsWith);
        assertThat(start).as(startsWith).isGreaterThanOrEqualTo(0);
        return html.substring(start, html.indexOf('>', start));
    }

    private static MockHttpSession sessionRemembering(String email) {
        MockHttpSession session = new MockHttpSession();
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setSession(session);
        LoginEmailMemory.remember(request, email);
        return session;
    }

    @Test
    void theLockedNoticeGetsItsWaitFromTheThrottleWindow() {
        ExtendedModelMap model = new ExtendedModelMap();

        String view = new LoginController().login(model, new MockHttpServletRequest());

        assertThat(view).isEqualTo("login");
        assertThat(model.get("lockMinutes")).isEqualTo(LoginThrottleFilter.WINDOW.toMinutes());
    }

    @Test
    void aFreshVisitHasAnEmptyEmailAndTheFocusOnIt() throws Exception {
        String html = page("/login", new MockHttpSession());

        assertThat(tag(html, EMAIL_INPUT)).doesNotContainPattern("value=\"[^\"]").contains("autofocus");
        assertThat(tag(html, "<input id=\"password\"")).doesNotContain("autofocus");
    }

    @Test
    void afterAFailedSignInTheTypedEmailIsPrefilledAndThePasswordGetsTheFocus() throws Exception {
        for (String path : new String[] {"/login?error", "/login?locked"}) {
            String html = page(path, sessionRemembering("ana@example.com"));

            assertThat(tag(html, EMAIL_INPUT)).as(path).contains("value=\"ana@example.com\"")
                    .doesNotContain("autofocus");
            assertThat(tag(html, "<input id=\"password\"")).as(path).contains("autofocus");
        }
    }

    @Test
    void theEmailIsShownOnlyOnce() throws Exception {
        MockHttpSession session = sessionRemembering("ana@example.com");

        page("/login?error", session);
        String second = page("/login", session);

        assertThat(second).doesNotContain("ana@example.com");
        assertThat(tag(second, EMAIL_INPUT)).contains("autofocus");
    }

    @Test
    void theEchoedEmailIsHtmlEscaped() throws Exception {
        String html = page("/login?error", sessionRemembering("\"><script>alert(1)</script>"));

        assertThat(html).doesNotContain("<script>alert(1)").contains("&quot;&gt;&lt;script&gt;");
    }
}
