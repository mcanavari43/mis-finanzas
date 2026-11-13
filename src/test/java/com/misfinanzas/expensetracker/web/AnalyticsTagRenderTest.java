package com.misfinanzas.expensetracker.web;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.context.MessageSourceAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;

import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/** The tracker {@code <script>} in the shared page head, with an {@link AnalyticsSettings} bean present. */
class AnalyticsTagRenderTest {

    private static final String ENABLED_TAG_MARKER = "https://analytics.example.org/script.js";

    @TestConfiguration
    static class EnabledConfig {
        @Bean
        AnalyticsSettings analyticsSettings() {
            return AnalyticsSettings.of("https://analytics.example.org", "123e4567-e89b-12d3-a456-426614174000",
                    "finanzas.example.org");
        }
    }

    @Nested
    @WebMvcTest({LandingController.class, PrivacyController.class, ContactSentController.class})
    @AutoConfigureMockMvc(addFilters = false)
    @ImportAutoConfiguration(MessageSourceAutoConfiguration.class)
    @Import(EnabledConfig.class)
    class WhenEnabled {

        @Autowired
        private MockMvc mockMvc;

        private String page(String path) throws Exception {
            return mockMvc.perform(get(path)).andReturn().getResponse().getContentAsString();
        }

        @Test
        void theHeadCarriesOneDeferredTrackerScriptWithTheGuardAttributes() throws Exception {
            String html = page("/");

            assertThat(html.split(Pattern.quote(ENABLED_TAG_MARKER), -1)).hasSize(2);
            String tag = html.substring(html.lastIndexOf("<script", html.indexOf(ENABLED_TAG_MARKER)),
                    html.indexOf("</script>", html.indexOf(ENABLED_TAG_MARKER)));
            assertThat(tag).contains("defer")
                    .contains("data-website-id=\"123e4567-e89b-12d3-a456-426614174000\"")
                    .contains("data-domains=\"finanzas.example.org\"")
                    .contains("data-exclude-hash=\"true\"")
                    .contains("data-do-not-track=\"true\"")
                    .contains("data-before-send=\"mfAnalyticsBeforeSend\"");
        }

        @Test
        void theAllowlistedLandingPageDropsTheSearchExclusionAndKeepsTheOtherGuards() throws Exception {
            String html = page("/");
            String tag = html.substring(html.lastIndexOf("<script", html.indexOf(ENABLED_TAG_MARKER)),
                    html.indexOf("</script>", html.indexOf(ENABLED_TAG_MARKER)));

            assertThat(tag).doesNotContain("data-exclude-search").contains("data-exclude-hash=\"true\"")
                    .contains("data-do-not-track=\"true\"").contains("data-before-send=\"mfAnalyticsBeforeSend\"");
        }

        @Test
        void aPageOutsideTheAllowlistKeepsTheSearchExclusion() throws Exception {
            String html = page("/privacidad");
            String tag = html.substring(html.lastIndexOf("<script", html.indexOf(ENABLED_TAG_MARKER)),
                    html.indexOf("</script>", html.indexOf(ENABLED_TAG_MARKER)));

            assertThat(tag).contains("data-exclude-search=\"true\"").contains("data-exclude-hash=\"true\"");
        }

        @Test
        void thePrivacyPageGetsItTooAndNoPageGetsAnInlineScript() throws Exception {
            for (String path : new String[] {"/", "/privacidad"}) {
                assertThat(page(path)).contains(ENABLED_TAG_MARKER)
                        .doesNotContainPattern("<script(?![^>]*\\ssrc=)[^>]*>");
            }
        }

        @Test
        void aFlashedEventRendersOneMetaAndNoEventRendersNone() throws Exception {
            String with = mockMvc.perform(get("/").flashAttr("analyticsEvent", "access-request-sent"))
                    .andReturn().getResponse().getContentAsString();
            String without = page("/");

            assertThat(with.split(Pattern.quote("<meta name=\"analytics-event\" content=\"access-request-sent\""), -1))
                    .hasSize(2);
            assertThat(without).doesNotContain("analytics-event");
        }
    }

    @Nested
    @WebMvcTest({LandingController.class, PrivacyController.class})
    @AutoConfigureMockMvc(addFilters = false)
    @ImportAutoConfiguration(MessageSourceAutoConfiguration.class)
    class WhenDisabled {

        @Autowired
        private MockMvc mockMvc;

        @Test
        void noTrackerWithoutAnAnalyticsBean() throws Exception {
            String html = mockMvc.perform(get("/")).andReturn().getResponse().getContentAsString();

            assertThat(html).doesNotContain("data-website-id").doesNotContain("script.js")
                    .contains("/js/app.js");
        }

        @Test
        void aFlashedEventRendersNoMetaWhenAnalyticsIsOff() throws Exception {
            String html = mockMvc.perform(get("/").flashAttr("analyticsEvent", "access-request-sent"))
                    .andReturn().getResponse().getContentAsString();

            assertThat(html).doesNotContain("analytics-event");
        }
    }
}
