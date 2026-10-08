package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.support.TestUsers;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;

@WebMvcTest(ToneController.class)
@Import(CookieTonePreferenceResolver.class)
class ToneControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void setTone_storesTheCookie_andReturnsToTheSamePageWithItsQuery() throws Exception {
        mockMvc.perform(post("/tone").with(csrf()).with(user(TestUsers.principal(1))).param("tone", "angry")
                        .param("returnTo", "/insights?period=2026-06&currency=USD"))
                .andExpect(redirectedUrl("/insights?period=2026-06&currency=USD"))
                .andExpect(header().string("Set-Cookie", allOf(
                        containsString("tone=angry"),
                        containsString("Max-Age=31536000"),
                        containsString("Path=/"),
                        containsString("SameSite=Lax"))));
    }

    @Test
    void setTone_acceptsSameOriginAbsoluteTargets_andRejectsOffSiteOnes() throws Exception {
        mockMvc.perform(post("/tone").with(csrf()).with(user(TestUsers.principal(1))).param("tone", "passive")
                        .param("returnTo", "http://localhost/dashboard?period=2026-01"))
                .andExpect(redirectedUrl("/dashboard?period=2026-01"));

        for (String unsafe : new String[] {"https://evil.example.com/insights", "//evil.example.com",
                "/\\evil.example.com", "javascript:alert(1)", "/insights\r\nX: y"}) {
            mockMvc.perform(post("/tone").with(csrf()).with(user(TestUsers.principal(1))).param("tone", "passive").param("returnTo", unsafe))
                    .andExpect(redirectedUrl("/dashboard"));
        }
    }

    @Test
    void setTone_storesNormal_forUnknownValues() throws Exception {
        mockMvc.perform(post("/tone").with(csrf()).with(user(TestUsers.principal(1))).param("tone", "furious").param("returnTo", "/insights"))
                .andExpect(header().string("Set-Cookie", containsString("tone=normal")));
    }

    @Test
    void cookieRoundTrip_andInvalidCookieFallsBackToNormal() {
        CookieTonePreferenceResolver resolver = new CookieTonePreferenceResolver();
        MockHttpServletRequest request = new MockHttpServletRequest();

        assertThat(resolver.resolve(request)).isEqualTo(Tone.NORMAL);

        request.setCookies(new Cookie("tone", "angry"));
        assertThat(resolver.resolve(request)).isEqualTo(Tone.ANGRY);

        request.setCookies(new Cookie("tone", " PASSIVE "));
        assertThat(resolver.resolve(request)).isEqualTo(Tone.PASSIVE);

        request.setCookies(new Cookie("tone", "<script>"));
        assertThat(resolver.resolve(request)).isEqualTo(Tone.NORMAL);
    }
}
