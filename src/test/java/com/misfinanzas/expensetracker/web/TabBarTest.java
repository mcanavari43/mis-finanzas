package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.extraction.ReceiptExtractionService;
import com.misfinanzas.expensetracker.service.BudgetService;
import com.misfinanzas.expensetracker.service.CategoryService;
import com.misfinanzas.expensetracker.support.TestUsers;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.context.MessageSourceAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The bottom tab bar of the layout, rendered through the Customize page. */
@WebMvcTest(CustomizeController.class)
@ImportAutoConfiguration(MessageSourceAutoConfiguration.class)
@org.springframework.context.annotation.Import(com.misfinanzas.expensetracker.support.PinnedClockConfig.class)
class TabBarTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private CategoryService categoryService;

    @MockitoBean
    private BudgetService budgetService;

    @MockitoBean
    private ReceiptExtractionService receiptExtractor;

    private String tabBar(String acceptLanguage) throws Exception {
        String html = mockMvc.perform(get("/customize").with(user(TestUsers.principal(1)))
                        .header("Accept-Language", acceptLanguage))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String bar = html.substring(html.indexOf("<nav class=\"tabbar\""));
        return bar.substring(0, bar.indexOf("</nav>"));
    }

    /** The bar's own items, in order: links that are tabs and the "+" disclosure. */
    private static List<String> items(String bar) {
        List<String> items = new ArrayList<>();
        Matcher m = Pattern.compile("<a class=\"tab(?: [^\"]*)?\"\\s+href=\"([^\"]+)\"|<details class=\"tab-menu\"").matcher(bar);
        while (m.find()) {
            items.add(m.group(1) != null ? m.group(1) : "+");
        }
        return items;
    }

    @Test
    void theBarIsPanelLedgerPlusInsightsCustomize() throws Exception {
        String bar = tabBar("es");

        assertThat(items(bar)).containsExactly("/dashboard", "/transactions", "+", "/insights", "/customize");
        assertThat(bar).contains("Panel", "Movimientos", "Análisis", "Personalizar")
                .doesNotContain("Nuevo gasto", "Nuevo ingreso", ">Escanear<");
    }

    @Test
    void thePlusIsTheRaisedBadgeAndOpensAMenuOfScanExpenseAndIncome() throws Exception {
        String bar = tabBar("es");

        assertThat(bar).containsPattern("<summary class=\"tab tab-primary\"\\s+aria-label=\"Añadir: escanear un ticket, un gasto o un ingreso\">")
                .containsPattern("<summary[^>]*>\\s*<span class=\"tab-primary-badge\" aria-hidden=\"true\">");
        String menu = bar.substring(bar.indexOf("<ul class=\"card tab-menu-list\">"));
        assertThat(menu).containsSubsequence(
                "href=\"/upload\"", "Escanear ticket",
                "href=\"/transactions/new?type=EXPENSE\"", "Gasto",
                "href=\"/transactions/new?type=INCOME\"", "Ingreso");
        assertThat(bar).doesNotContain(" style=\"").doesNotContainPattern("\\son[a-z]+=\"");
    }

    @Test
    void customizeIsTheCurrentPage_andThePlusIsNotActive() throws Exception {
        String bar = tabBar("es");

        assertThat(bar).containsPattern("<a class=\"tab is-active\"\\s+href=\"/customize\"\\s+aria-current=\"page\">")
                .containsPattern("<summary class=\"tab tab-primary\"\\s+aria-label");
        assertThat(bar.substring(bar.indexOf("<details"), bar.indexOf("</details>"))).doesNotContain("aria-current");
    }

    @Test
    void withoutReceiptScanningTheMenuOffersOnlyExpenseAndIncome() throws Exception {
        when(receiptExtractor.isDisabled()).thenReturn(true);

        String bar = tabBar("es");

        assertThat(bar).doesNotContain("href=\"/upload\"", "Escanear ticket")
                .contains("aria-label=\"Añadir: un gasto o un ingreso\"")
                .contains("href=\"/transactions/new?type=EXPENSE\"", "href=\"/transactions/new?type=INCOME\"");
        assertThat(items(bar)).containsExactly("/dashboard", "/transactions", "+", "/insights", "/customize");
    }

    @Test
    void theLabelsAreItalianForAnItalianBrowser() throws Exception {
        String bar = tabBar("it");

        assertThat(bar).contains("Personalizza", "Scansiona scontrino", "Spesa", "Entrata", "Analisi");
    }
}
