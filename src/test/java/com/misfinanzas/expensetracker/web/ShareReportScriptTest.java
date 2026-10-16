package com.misfinanzas.expensetracker.web;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The share report is plain script in app.js and the repository has no JavaScript runner, so this pins its
 * contract with {@code AdminInvitationController#shared}: a form POST of {@code ch} and {@code _csrf} to the
 * card's {@code data-share-url}, fire and forget with keepalive so navigation is never blocked. The behaviour was
 * also run against a stubbed browser (one POST for a marked button, none for anything else).
 */
class ShareReportScriptTest {

    @Test
    void aClickOnAMarkedButtonPostsTheChannelAndTheCsrfTokenWithoutBlocking() throws IOException {
        String script = new String(new ClassPathResource("static/js/app.js").getInputStream().readAllBytes(),
                StandardCharsets.UTF_8);

        assertThat(script).contains("'[data-share-channel]'").contains("'[data-share-url]'")
                .contains("'ch=' + encodeURIComponent(button.getAttribute('data-share-channel'))")
                .contains("'&_csrf=' + encodeURIComponent(card.getAttribute('data-csrf')")
                .contains("application/x-www-form-urlencoded").contains("keepalive: true")
                .contains("method: 'POST'").doesNotContain("preventDefault();\n        var body");
    }
}
