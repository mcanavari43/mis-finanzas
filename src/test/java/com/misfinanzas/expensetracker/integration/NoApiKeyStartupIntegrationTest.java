package com.misfinanzas.expensetracker.integration;

import org.junit.jupiter.api.BeforeEach;
import com.misfinanzas.expensetracker.support.Owners;
import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.support.TestUsers;
import com.misfinanzas.expensetracker.repository.TransactionRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

/**
 * Boots the full context with blank API keys and the real default
 * {@code OpenAiCompatibleReceiptExtractor} (not mocked): the app must start, uploads
 * must fall back to the manual-entry form without any network call, and
 * manual entry, ledger and dashboard must keep working.
 */
@SpringBootTest(properties = {
        "anthropic.api-key=",
        "gemini.api-key=",
        "openrouter.api-key=",
        "spring.datasource.url=jdbc:h2:mem:NoApiKeyStartupIntegrationTest;DB_CLOSE_DELAY=-1"})
@AutoConfigureMockMvc
@Transactional
class NoApiKeyStartupIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private TransactionRepository transactionRepository;

    @Autowired
    private UserRepository userRepository;

    private long userId;

    @BeforeEach
    void createOwner() {
        userId = Owners.create(userRepository, "owner@example.com");
    }

    @Test
    void upload_fallsBackToManualEntry_whenNoApiKeyIsConfigured() throws Exception {
        MockMultipartFile photo = new MockMultipartFile("photo", "receipt.jpg", "image/jpeg", new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 0x10});

        mockMvc.perform(multipart("/upload").file(photo).with(csrf()).with(user(TestUsers.principal(userId))))
                .andExpect(status().isOk())
                .andExpect(view().name("confirm"))
                .andExpect(model().attribute("unreadableNotice", true));
    }

    @Test
    void manualEntryLedgerAndDashboard_work_whenNoApiKeyIsConfigured() throws Exception {
        mockMvc.perform(post("/transactions").with(csrf()).with(user(TestUsers.principal(userId)))
                        .param("type", "EXPENSE")
                        .param("amount", "12.30")
                        .param("currency", "EUR")
                        .param("date", "2026-06-10")
                        .param("concept", "Bakery")
                        .param("category", "Food"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/transactions?period=2026-06"));

        assertThat(Owners.transactionsOf(transactionRepository, userId)).hasSize(1);
        mockMvc.perform(get("/transactions").with(user(TestUsers.principal(userId)))).andExpect(status().isOk());
        mockMvc.perform(get("/dashboard").with(user(TestUsers.principal(userId))).param("period", "2026-06"))
                .andExpect(status().isOk())
                .andExpect(model().attribute("selectedCurrency", "EUR"));
    }
}
