package com.misfinanzas.expensetracker.security;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.ApplicationContext;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrlPattern;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Outside the demo profile the auto-login must not exist anywhere: not as a bean, not in any chain. */
@SpringBootTest
@AutoConfigureMockMvc
class DemoFilterIsolationTest {

    @Autowired
    private ApplicationContext context;

    @Autowired
    private FilterChainProxy filterChainProxy;

    @Autowired
    private MockMvc mockMvc;

    @Test
    void noBeanOrFilterRegistrationOfTheDemoFilterExists() {
        assertThat(context.getBeansOfType(DemoAutoLoginFilter.class)).isEmpty();
        assertThat(context.getBeansOfType(FilterRegistrationBean.class).values())
                .noneMatch(registration -> registration.getFilter() instanceof DemoAutoLoginFilter);
    }

    @Test
    void noSecurityChainContainsTheDemoFilter() {
        assertThat(filterChainProxy.getFilterChains()).isNotEmpty();
        filterChainProxy.getFilterChains().forEach(chain -> assertThat(chain.getFilters())
                .noneMatch(filter -> filter instanceof DemoAutoLoginFilter));
    }

    @Test
    void anAnonymousVisitorIsSentToTheLoginPage() throws Exception {
        // "/" is the public landing page outside the demo; an app page shows the visitor is not signed in.
        mockMvc.perform(get("/dashboard")).andExpect(status().isFound()).andExpect(redirectedUrlPattern("**/login"));
    }
}
