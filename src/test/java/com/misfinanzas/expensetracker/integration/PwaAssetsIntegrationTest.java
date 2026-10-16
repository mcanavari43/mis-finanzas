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
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Static PWA assets go through the full security chain and must be served
 * to anonymous GETs, and every page head must reference them.
 */
@SpringBootTest
@AutoConfigureMockMvc
class PwaAssetsIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private ReceiptExtractionService receiptExtractor;

    @Test
    void staticAssets_areServedToCrossOriginGets() throws Exception {
        for (String path : new String[] {"/manifest.webmanifest", "/css/app.css", "/js/app.js",
                "/icons/icon.svg", "/icons/icon-192.png", "/icons/icon-512.png", "/icons/apple-touch-icon.png"}) {
            mockMvc.perform(get(path).header("Origin", "https://elsewhere.example.com"))
                    .andExpect(status().isOk());
        }
    }

    @Test
    void manifest_declaresStandaloneAppStartingAtDashboard() throws Exception {
        mockMvc.perform(get("/manifest.webmanifest"))
                .andExpect(status().isOk())
                .andExpect(content().string(allOf(
                        containsString("\"start_url\": \"/dashboard\""),
                        containsString("\"display\": \"standalone\""),
                        containsString("/icons/icon-512.png"))));
    }

    @Test
    void everyPage_hasExactlyOneHeadAndOneMainNavigation() throws Exception {
        for (String path : new String[] {"/dashboard", "/transactions", "/upload", "/insights", "/customize",
                "/transactions/new", "/settings"}) {
            String html = mockMvc.perform(get(path).with(user(TestUsers.principal(1)))).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            org.assertj.core.api.Assertions.assertThat(html.split("<head>", -1)).as(path).hasSize(2);
            org.assertj.core.api.Assertions.assertThat(html.split("class=\"tabbar\"", -1)).as(path).hasSize(2);
        }
    }

    @Test
    void thePlusShowsActiveOnTheScanExpenseAndIncomePages_andMarksTheCurrentItem() throws Exception {
        String[][] pages = {
                {"/upload", "/upload"},
                {"/transactions/new?type=EXPENSE", "/transactions/new?type=EXPENSE"},
                {"/transactions/new?type=INCOME", "/transactions/new?type=INCOME"}};
        for (String[] page : pages) {
            String html = mockMvc.perform(get(page[0]).with(user(TestUsers.principal(1)))).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            org.assertj.core.api.Assertions.assertThat(html).as(page[0])
                    .containsPattern("<summary class=\"tab tab-primary is-active\"")
                    .containsPattern("href=\"" + java.util.regex.Pattern.quote(page[1]) + "\"\\s+aria-current=\"page\"");
        }
        String dashboard = mockMvc.perform(get("/dashboard").with(user(TestUsers.principal(1))))
                .andReturn().getResponse().getContentAsString();
        org.assertj.core.api.Assertions.assertThat(dashboard).contains("<summary class=\"tab tab-primary\"");
    }

    @Test
    void everyPage_worksUnderASelfOnlyCsp_withoutInlineScriptsOrStyles() throws Exception {
        for (String path : new String[] {"/dashboard", "/transactions", "/upload", "/insights", "/customize",
                "/transactions/new", "/settings"}) {
            String html = mockMvc.perform(get(path).with(user(TestUsers.principal(1)))).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            org.assertj.core.api.Assertions.assertThat(html).as(path)
                    .doesNotContainPattern("<script(?![^>]*\\ssrc=)[^>]*>")
                    .doesNotContain(" style=\"")
                    .doesNotContainPattern("\\son[a-z]+=\"")
                    .doesNotContain("demo-banner");
        }
    }

    @Test
    void pageHead_linksManifestIconsAndIosWebAppMeta() throws Exception {
        mockMvc.perform(get("/upload").with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andExpect(content().string(allOf(
                        containsString("viewport-fit=cover"),
                        containsString("<link rel=\"manifest\" href=\"/manifest.webmanifest\""),
                        containsString("rel=\"apple-touch-icon\" sizes=\"180x180\" href=\"/icons/apple-touch-icon.png\""),
                        containsString("name=\"apple-mobile-web-app-capable\" content=\"yes\""),
                        containsString("name=\"apple-mobile-web-app-status-bar-style\""),
                        containsString("name=\"apple-mobile-web-app-title\""),
                        containsString("name=\"theme-color\""),
                        containsString("accept=\"image/jpeg,image/png,image/gif,image/webp\""))));
    }
}
