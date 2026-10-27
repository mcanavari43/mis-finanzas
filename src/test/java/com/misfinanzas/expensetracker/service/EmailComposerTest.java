package com.misfinanzas.expensetracker.service;

import org.junit.jupiter.api.Test;
import org.springframework.context.support.StaticMessageSource;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templatemode.TemplateMode;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;

import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The shared HTML layout every email reuses, and the plain-text twin built from the same content. */
class EmailComposerTest {

    private static final Locale ES = Locale.forLanguageTag("es");
    private static final String BASE = "https://finanzas.example.org";

    private final EmailComposer composer = composer(BASE);

    private static EmailComposer composer(String baseUrl) {
        ClassLoaderTemplateResolver resolver = new ClassLoaderTemplateResolver();
        resolver.setPrefix("templates/");
        resolver.setSuffix(".html");
        resolver.setTemplateMode(TemplateMode.HTML);
        resolver.setCharacterEncoding("UTF-8");
        TemplateEngine engine = new SpringTemplateEngine();
        engine.setTemplateResolver(resolver);
        StaticMessageSource messages = new StaticMessageSource();
        messages.addMessage("mail.layout.brand", ES, "Mis Finanzas");
        messages.addMessage("mail.layout.logoAlt", ES, "Logo de Mis Finanzas");
        return new EmailComposer(messages, engine, PublicBaseUrl.of(baseUrl, true));
    }

    private static EmailContent content() {
        return new EmailContent("Asunto", "Hola:", "Un mensaje.", "Abrir", BASE + "/reset?token=abc_-123",
                List.of("Primera nota.", "Segunda nota."));
    }

    @Test
    void theTextPartIsTheGreetingTheMessageTheLinkAndTheNotesInOrder() {
        OutboundEmail email = composer.compose("ana@example.com", ES, content());

        assertThat(email.to()).isEqualTo("ana@example.com");
        assertThat(email.subject()).isEqualTo("Asunto");
        assertThat(email.text()).isEqualTo(
                "Hola:\n\nUn mensaje.\n\n" + BASE + "/reset?token=abc_-123\n\nPrimera nota.\n\nSegunda nota.\n");
    }

    @Test
    void withoutAButtonTheTextHasNoLinkAndTheHtmlNoButton() {
        EmailContent plain = new EmailContent("Asunto", "Hola:", "Un mensaje.", null, null, List.of("Nota."));

        OutboundEmail email = composer.compose("ana@example.com", ES, plain);

        assertThat(email.text()).isEqualTo("Hola:\n\nUn mensaje.\n\nNota.\n");
        assertThat(email.html()).doesNotContain("<a ");
    }

    @Test
    void theHeaderShowsTheLogoAt48pxFromAnAbsoluteHttpsUrlWithAltText() {
        String html = composer.compose("ana@example.com", ES, content()).html();

        assertThat(html).contains("src=\"https://finanzas.example.org/icons/icon-192.png\"")
                .contains("width=\"48\"").contains("height=\"48\"")
                .contains("alt=\"Logo de Mis Finanzas\"")
                .contains(">Mis Finanzas<")
                .doesNotContain("data:").doesNotContain("cid:").doesNotContain(".svg");
    }

    @Test
    void theLogoTheEmailPointsToIsShippedWithTheApp() {
        assertThat(getClass().getResource("/static" + EmailComposer.LOGO_PATH)).isNotNull();
    }

    @Test
    void theButtonIsATableBasedLinkInThePrimaryColor() {
        String html = composer.compose("ana@example.com", ES, content()).html();

        assertThat(html).contains("href=\"" + BASE + "/reset?token=abc_-123\"")
                .containsPattern("<table[^>]*role=\"presentation\"[^>]*>")
                .contains("bgcolor=\"#4b45d6\"")
                .contains(">Abrir<");
    }

    @Test
    void theLayoutIsNarrowAndLoadsNothingExternal() {
        String html = composer.compose("ana@example.com", ES, content()).html();

        assertThat(html).contains("max-width:560px")
                .contains("color-scheme")
                .doesNotContain("<script").doesNotContain("<link").doesNotContain("@import")
                .doesNotContainPattern("url\\(")
                .doesNotContainPattern("<img[^>]*src=\"(?!https://finanzas\\.example\\.org/icons/)");
    }

    @Test
    void everyDynamicValueIsEscaped() {
        EmailContent hostile = new EmailContent("S", "<b>Hola</b>", "a & <script>alert(1)</script>", "\"><x>",
                BASE + "/reset?token=a\"onmouseover=\"x", List.of("<i>nota</i>"));

        String html = composer.compose("ana@example.com", ES, hostile).html();

        assertThat(html).doesNotContain("<script>alert").doesNotContain("<b>Hola").doesNotContain("<i>nota")
                .doesNotContain("<x>").doesNotContain("onmouseover=\"x")
                .contains("&lt;b&gt;Hola&lt;/b&gt;").contains("a &amp; &lt;script&gt;")
                .contains("&lt;i&gt;nota&lt;/i&gt;");
    }

    @Test
    void theFooterShowsThePublicHostFromConfigurationNotFromTheTemplate() {
        String html = composer("https://otra.example.net").compose("ana@example.com", ES, content()).html();

        assertThat(html).contains("otra.example.net").doesNotContain("omnigestion");
    }

    @Test
    void theDocumentLanguageFollowsTheRecipientLanguage() {
        assertThat(composer.compose("ana@example.com", ES, content()).html()).contains("<html lang=\"es\"");
    }

    @Test
    void aButtonNeedsBothItsLabelAndItsLink() {
        assertThatThrownBy(() -> new EmailContent("S", "G", "M", "Label", null, List.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theContentNeverPrintsItsLink() {
        assertThat(content().toString()).doesNotContain("abc_-123").doesNotContain("Primera");
    }
}
