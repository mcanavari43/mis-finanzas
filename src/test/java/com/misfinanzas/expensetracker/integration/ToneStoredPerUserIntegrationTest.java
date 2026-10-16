package com.misfinanzas.expensetracker.integration;

import com.misfinanzas.expensetracker.extraction.ReceiptExtractionService;
import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.support.Owners;
import com.misfinanzas.expensetracker.support.TestUsers;
import com.misfinanzas.expensetracker.web.Tone;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The tone lives in {@code users.tone} (R5 spirit: one account never reads or writes another's preference). */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:ToneStoredPerUserIntegrationTest;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
@Transactional
class ToneStoredPerUserIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository users;

    @MockitoBean
    private ReceiptExtractionService receiptExtractor;

    private long ana;
    private long bob;

    @BeforeEach
    void createTwoAccounts() {
        ana = Owners.create(users, "ana@example.com");
        bob = Owners.create(users, "bob@example.com");
    }

    @Test
    void theToneIsStoredOnTheCallersRow_notInACookie() throws Exception {
        mockMvc.perform(post("/tone").with(csrf()).with(user(TestUsers.principal(ana))).param("tone", "angry")
                        .param("returnTo", "/insights"))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().doesNotExist("Set-Cookie"));

        assertThat(users.findToneById(ana)).contains("angry");
        assertThat(users.findToneById(bob)).contains("normal");
    }

    @Test
    void eachAccountSeesItsOwnTone_andIgnoresTheCookieAndTheRequest() throws Exception {
        users.updateTone(ana, "angry");
        users.updateTone(bob, "passive");

        mockMvc.perform(get("/dashboard").with(user(TestUsers.principal(ana)))
                        .cookie(new Cookie("tone", "passive")).param("tone", "passive").param("userId", "" + bob))
                .andExpect(status().isOk())
                .andExpect(model().attribute("tone", Tone.ANGRY));
        mockMvc.perform(get("/insights").with(user(TestUsers.principal(bob))))
                .andExpect(status().isOk())
                .andExpect(model().attribute("tone", Tone.PASSIVE));
    }

    @Test
    void aRequestCannotPointTheWriteAtAnotherAccount() throws Exception {
        mockMvc.perform(post("/tone").with(csrf()).with(user(TestUsers.principal(ana))).param("tone", "angry")
                        .param("userId", "" + bob).param("id", "" + bob).header("X-User-Id", "" + bob))
                .andExpect(status().is3xxRedirection());

        assertThat(users.findToneById(ana)).contains("angry");
        assertThat(users.findToneById(bob)).contains("normal");
    }

    @Test
    void anUnknownToneIsStoredAsNormal() throws Exception {
        users.updateTone(ana, "angry");

        mockMvc.perform(post("/tone").with(csrf()).with(user(TestUsers.principal(ana))).param("tone", "furious"))
                .andExpect(status().is3xxRedirection());

        assertThat(users.findToneById(ana)).contains("normal");
    }
}
