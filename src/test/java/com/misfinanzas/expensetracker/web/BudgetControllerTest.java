package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.support.TestUsers;
import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.domain.CategoryBudget;
import com.misfinanzas.expensetracker.service.BudgetService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.context.MessageSourceAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.util.List;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

@WebMvcTest(BudgetController.class)
@ImportAutoConfiguration(MessageSourceAutoConfiguration.class)
class BudgetControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private BudgetService budgetService;

    @Test
    void list_rendersBudgetsAndCategoryChoices() throws Exception {
        Category ocio = new Category(1L, "Ocio", "ocio");
        when(budgetService.findAll(1L)).thenReturn(List.of(new CategoryBudget(1L, ocio, "EUR", new BigDecimal("150.00"))));
        when(budgetService.categories(1L)).thenReturn(List.of(ocio));

        mockMvc.perform(get("/budgets").with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andExpect(view().name("budgets"))
                .andExpect(content().string(containsString("Presupuestos")))
                .andExpect(content().string(containsString("value=\"150.00\"")));
    }

    @Test
    void list_linksToTheCategoriesPage() throws Exception {
        mockMvc.perform(get("/budgets").with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content().string(
                        org.hamcrest.Matchers.containsString("href=\"/categories\"")));
    }

    @Test
    void save_normalizesCurrencyAndRedirects() throws Exception {
        mockMvc.perform(post("/budgets").with(csrf()).with(user(TestUsers.principal(1))).param("categoryId", "3").param("currency", " eur ")
                        .param("monthlyLimit", "200.00"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/budgets"));

        verify(budgetService).save(1L, 3L, "EUR", new BigDecimal("200.00"));
    }

    @Test
    void save_rejectsInvalidInput_withoutSaving() throws Exception {
        mockMvc.perform(post("/budgets").with(csrf()).with(user(TestUsers.principal(1))).param("categoryId", "3").param("currency", "EURO")
                        .param("monthlyLimit", "-5"))
                .andExpect(status().isOk())
                .andExpect(view().name("budgets"))
                .andExpect(model().attributeHasFieldErrors("form", "currency", "monthlyLimit"))
                .andExpect(content().string(containsString("La moneda debe ser un código de 3 letras")));

        mockMvc.perform(post("/budgets").with(csrf()).with(user(TestUsers.principal(1))).param("currency", "EUR").param("monthlyLimit", "10.555"))
                .andExpect(status().isOk())
                .andExpect(model().attributeHasFieldErrors("form", "categoryId", "monthlyLimit"));

        verify(budgetService, never()).save(org.mockito.ArgumentMatchers.anyLong(), any(), any(), any());
    }

    @Test
    void updateLimit_acceptsPositiveAmounts_andRejectsOthers() throws Exception {
        mockMvc.perform(post("/budgets/4").with(csrf()).with(user(TestUsers.principal(1))).param("monthlyLimit", "120.50"))
                .andExpect(redirectedUrl("/budgets"));
        verify(budgetService).updateLimit(1L, 4L, new BigDecimal("120.50"));

        mockMvc.perform(post("/budgets/5").with(csrf()).with(user(TestUsers.principal(1))).param("monthlyLimit", "0"))
                .andExpect(status().isOk())
                .andExpect(model().attribute("limitError", 5L));
        mockMvc.perform(post("/budgets/5").with(csrf()).with(user(TestUsers.principal(1))).param("monthlyLimit", "1.999"))
                .andExpect(status().isOk())
                .andExpect(model().attribute("limitError", 5L));
        verify(budgetService, never()).updateLimit(org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.eq(5L), any());
    }

    @Test
    void delete_removesAndRedirects() throws Exception {
        mockMvc.perform(post("/budgets/4/delete").with(csrf()).with(user(TestUsers.principal(1)))).andExpect(redirectedUrl("/budgets"));
        verify(budgetService).delete(1L, 4L);
    }

    @Test
    void everyRouteActsOnTheAuthenticatedUsersId() throws Exception {
        Category theirs = new Category(2L, "Zapatos", "zapatos");
        when(budgetService.findAll(2L)).thenReturn(List.of(new CategoryBudget(2L, theirs, "USD", new BigDecimal("33.00"))));
        when(budgetService.categories(2L)).thenReturn(List.of(theirs));

        mockMvc.perform(get("/budgets").with(user(TestUsers.principal(2))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Zapatos")));
        mockMvc.perform(post("/budgets/4/delete").with(csrf()).with(user(TestUsers.principal(2))))
                .andExpect(redirectedUrl("/budgets"));
        mockMvc.perform(post("/budgets").with(csrf()).with(user(TestUsers.principal(2))).param("categoryId", "9")
                        .param("currency", "usd").param("monthlyLimit", "10.00"))
                .andExpect(redirectedUrl("/budgets"));

        verify(budgetService).delete(2L, 4L);
        verify(budgetService).save(2L, 9L, "USD", new BigDecimal("10.00"));
        verify(budgetService, never()).delete(org.mockito.ArgumentMatchers.eq(1L), any());
    }
}
