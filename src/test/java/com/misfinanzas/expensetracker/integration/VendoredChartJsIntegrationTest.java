package com.misfinanzas.expensetracker.integration;

import com.misfinanzas.expensetracker.support.TestUsers;
import com.misfinanzas.expensetracker.extraction.ReceiptExtractionService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.io.InputStream;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Chart.js is served from the app itself, through the content-hashed resource
 * chain. The test application.yml replaces the main one, so the chain settings
 * from src/main/resources/application.yml are repeated here.
 */
@SpringBootTest(properties = {
        "spring.web.resources.chain.strategy.content.enabled=true",
        "spring.web.resources.chain.strategy.content.paths=/css/**,/js/**"})
@AutoConfigureMockMvc
class VendoredChartJsIntegrationTest {

    /** sha384 of dist/chart.umd.js in the npm-verified chart.js-4.4.7 tarball. */
    private static final String CHART_JS_SHA384 = "zYPBGXwO4633CABX/5Spf6emCKUJCfoOkhOMYyxMsatqQZPnDblmmOewfjsIVWCM";

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private ReceiptExtractionService receiptExtractor;

    @Test
    void vendoredFile_matchesTheVerifiedUpstreamRelease() throws Exception {
        try (InputStream in = new ClassPathResource("static/js/vendor/chart.umd.js").getInputStream()) {
            byte[] digest = MessageDigest.getInstance("SHA-384").digest(in.readAllBytes());
            assertThat(Base64.getEncoder().encodeToString(digest)).isEqualTo(CHART_JS_SHA384);
        }
    }

    @Test
    void dashboard_loadsChartJsFromAContentHashedLocalUrl_notACdn() throws Exception {
        MvcResult result = mockMvc.perform(get("/dashboard").with(user(TestUsers.principal(1)))).andExpect(status().isOk()).andReturn();
        String html = result.getResponse().getContentAsString();

        assertThat(html).doesNotContain("cdn.jsdelivr.net");
        Matcher src = Pattern.compile("src=\"(/js/vendor/chart\\.umd-[0-9a-f]{32}\\.js)\"").matcher(html);
        assertThat(src.find()).as("content-hashed Chart.js URL in %s", html).isTrue();

        mockMvc.perform(get(src.group(1))).andExpect(status().isOk());
    }
}
