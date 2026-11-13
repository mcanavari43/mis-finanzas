package com.misfinanzas.expensetracker.security;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * The pages that carry a one-time token in their url send no referrer at all, independent of any script: after
 * a redirect from them, {@code document.referrer} (which the analytics tracker reads) must not hold the token even
 * when {@code app.js} fails to load. Every other page keeps the global {@code same-origin} policy.
 */
@SpringBootTest
@AutoConfigureMockMvc
class TokenPageReferrerIT {

    private static final String NO_REFERRER = "<meta name=\"referrer\" content=\"no-referrer\"";

    @Autowired
    private MockMvc mockMvc;

    @ParameterizedTest
    @ValueSource(strings = {"/register?token=abc", "/reset?token=abc", "/register", "/reset"})
    void tokenPagesDeclareNoReferrer(String path) throws Exception {
        assertThat(mockMvc.perform(get(path)).andReturn().getResponse().getContentAsString())
                .contains(NO_REFERRER);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/", "/?utm_source=whatsapp", "/contacto", "/login", "/privacidad"})
    void otherPagesKeepTheGlobalPolicy(String path) throws Exception {
        var reply = mockMvc.perform(get(path)).andReturn().getResponse();

        assertThat(reply.getContentAsString()).doesNotContain("name=\"referrer\"");
        assertThat(reply.getHeaders("Referrer-Policy")).containsExactly("same-origin");
    }
}
