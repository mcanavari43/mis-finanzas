package com.misfinanzas.expensetracker.integration;

import com.misfinanzas.expensetracker.support.TestUsers;
import com.misfinanzas.expensetracker.extraction.ReceiptExtractionService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

/**
 * The bare domain must land a signed-in user on the dashboard (anonymous visitors get the landing page,
 * see LandingPageIntegrationTest), and unknown paths must render
 * the localized "not found" page with a 404 instead of the generic error.
 */
@SpringBootTest
@AutoConfigureMockMvc
class RootAndNotFoundIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private ReceiptExtractionService receiptExtractor;

    @Test
    void root_redirectsToDashboard() throws Exception {
        mockMvc.perform(get("/").with(user(TestUsers.principal(1))))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/dashboard"));
    }

    @Test
    void unknownPath_rendersLocalizedNotFoundPage() throws Exception {
        mockMvc.perform(get("/no-such-page").with(user(TestUsers.principal(1))))
                .andExpect(status().isNotFound())
                .andExpect(view().name("error"))
                .andExpect(model().attribute("errorMessageKey", "error.notFound"));
    }
}
