package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.support.TestUsers;
import com.misfinanzas.expensetracker.service.BudgetService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.context.MessageSourceAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(BudgetController.class)
@ImportAutoConfiguration(MessageSourceAutoConfiguration.class)
class BudgetControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private BudgetService budgetService;

    @Test
    void theOldPageRedirectsToCustomize() throws Exception {
        mockMvc.perform(get("/budgets").with(user(TestUsers.principal(1))))
                .andExpect(status().isFound())
                .andExpect(redirectedUrl("/customize"));
    }

    @Test
    void save_normalizesCurrencyAndRedirects() throws Exception {
        mockMvc.perform(post("/budgets").with(csrf()).with(user(TestUsers.principal(1))).param("categoryId", "3").param("currency", " eur ")
                        .param("monthlyLimit", "200.00"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/customize"));

        verify(budgetService).save(1L, 3L, "EUR", new BigDecimal("200.00"));
    }

    @Test
    void save_rejectsInvalidInput_withoutSaving() throws Exception {
        mockMvc.perform(post("/budgets").with(csrf()).with(user(TestUsers.principal(1))).param("categoryId", "3").param("currency", "EURO")
                        .param("monthlyLimit", "-5"))
                .andExpect(redirectedUrl("/customize"))
                .andExpect(flash().attribute("error", "customize.currencyInvalid"));

        mockMvc.perform(post("/budgets").with(csrf()).with(user(TestUsers.principal(1))).param("currency", "EUR").param("monthlyLimit", "10.555"))
                .andExpect(redirectedUrl("/customize"))
                .andExpect(flash().attribute("error", "budgets.limitInvalid"));

        verify(budgetService, never()).save(org.mockito.ArgumentMatchers.anyLong(), any(), any(), any());
    }

    @Test
    void updateLimit_acceptsPositiveAmounts_andRejectsOthers() throws Exception {
        mockMvc.perform(post("/budgets/4").with(csrf()).with(user(TestUsers.principal(1))).param("monthlyLimit", "120.50"))
                .andExpect(redirectedUrl("/customize"));
        verify(budgetService).updateLimit(1L, 4L, new BigDecimal("120.50"));

        for (String bad : new String[] {"0", "1.999"}) {
            mockMvc.perform(post("/budgets/5").with(csrf()).with(user(TestUsers.principal(1))).param("monthlyLimit", bad))
                    .andExpect(redirectedUrl("/customize"))
                    .andExpect(flash().attribute("error", "budgets.limitInvalid"));
        }
        verify(budgetService, never()).updateLimit(org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.eq(5L), any());
    }

    @Test
    void delete_removesAndRedirects() throws Exception {
        mockMvc.perform(post("/budgets/4/delete").with(csrf()).with(user(TestUsers.principal(1)))).andExpect(redirectedUrl("/customize"));
        verify(budgetService).delete(1L, 4L);
    }

    @Test
    void everyRouteActsOnTheAuthenticatedUsersId() throws Exception {
        mockMvc.perform(post("/budgets/4/delete").with(csrf()).with(user(TestUsers.principal(2))))
                .andExpect(redirectedUrl("/customize"));
        mockMvc.perform(post("/budgets").with(csrf()).with(user(TestUsers.principal(2))).param("categoryId", "9")
                        .param("currency", "usd").param("monthlyLimit", "10.00"))
                .andExpect(redirectedUrl("/customize"));

        verify(budgetService).delete(2L, 4L);
        verify(budgetService).save(2L, 9L, "USD", new BigDecimal("10.00"));
        verify(budgetService, never()).delete(org.mockito.ArgumentMatchers.eq(1L), any());
    }
}
