package com.misfinanzas.expensetracker.web;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The expense/income toggle on the confirm page owns the generic {@code .segmented} class. The admin screens use
 * their own {@code .admin-segmented*} classes, so a later rule can never change the toggle's layout.
 */
class SegmentedStylesScopeTest {

    private static String read(String path) throws IOException {
        return new ClassPathResource(path).getContentAsString(StandardCharsets.UTF_8);
    }

    @Test
    void theGenericSegmentedClassIsDefinedOnceAndHasNoOptionRuleThatTheAdminCouldShare() throws IOException {
        String css = read("static/css/app.css");

        assertThat(Pattern.compile("(?m)^\\.segmented\\s*\\{").matcher(css).results().count()).isEqualTo(1);
        assertThat(css).doesNotContain(".segmented-option");
        assertThat(css).contains(".admin-segmented {").contains(".admin-segmented-option");
    }

    @Test
    void theConfirmPageStillUsesTheGenericClassAndTheAdminPagesDoNot() throws IOException {
        assertThat(read("templates/confirm.html")).contains("<div class=\"segmented\">")
                .doesNotContain("admin-segmented");
        for (String page : new String[] {"fragments", "requests"}) {
            assertThat(read("templates/admin/" + page + ".html")).doesNotContain("class=\"segmented");
        }
    }
}
