package com.misfinanzas.expensetracker.config;

import com.misfinanzas.expensetracker.web.AnalyticsSettings;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class SecurityConfigCspTest {

    private static final String ORIGIN = "https://analytics.example.org";
    private static final AnalyticsSettings ENABLED = AnalyticsSettings.of(ORIGIN,
            "123e4567-e89b-12d3-a456-426614174000", "finanzas.example.org");

    private static Map<String, String> directives(String policy) {
        Map<String, String> map = new LinkedHashMap<>();
        Arrays.stream(policy.split(";")).map(String::strip).forEach(d -> {
            int space = d.indexOf(' ');
            map.put(d.substring(0, space), d.substring(space + 1));
        });
        return map;
    }

    @Test
    void disabledIsTheOriginalPolicyItself() {
        assertThat(SecurityConfig.contentSecurityPolicy(AnalyticsSettings.disabled()))
                .isSameAs(SecurityConfig.CONTENT_SECURITY_POLICY);
    }

    @Test
    void enabledAddsTheOriginToScriptSrcAndConnectSrcOnly() {
        Map<String, String> original = directives(SecurityConfig.CONTENT_SECURITY_POLICY);
        Map<String, String> enabled = directives(SecurityConfig.contentSecurityPolicy(ENABLED));

        assertThat(enabled.keySet()).containsExactlyElementsOf(original.keySet());
        assertThat(enabled.get("script-src")).isEqualTo("'self' " + ORIGIN);
        assertThat(enabled.get("connect-src")).isEqualTo("'self' " + ORIGIN);
        original.keySet().stream().filter(k -> !k.equals("script-src") && !k.equals("connect-src"))
                .forEach(k -> assertThat(enabled.get(k)).isEqualTo(original.get(k)));
    }

    @Test
    void enabledIntroducesNoUnsafeOrInlineSource() {
        assertThat(SecurityConfig.contentSecurityPolicy(ENABLED)).doesNotContain("unsafe", "data:", "blob:", "*")
                .doesNotContain("nonce-");
    }
}
