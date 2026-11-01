package com.misfinanzas.expensetracker.service;

import org.springframework.context.MessageSource;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Lays an {@link EmailContent} out in the one layout every email shares ({@code templates/mail/message.html}: logo
 * and name, body with an optional button, footer with the public host) and builds its plain-text twin from the same
 * content, so the two parts cannot drift apart. Every dynamic value reaches the HTML through Thymeleaf's escaping
 * ({@code th:text}, {@code th:href}).
 */
public class EmailComposer {

    static final String LOGO_PATH = "/icons/icon-192.png";
    private static final String TEMPLATE = "mail/message";

    private final MessageSource messages;
    private final TemplateEngine engine;
    private final PublicBaseUrl baseUrl;

    public EmailComposer(MessageSource messages, TemplateEngine engine, PublicBaseUrl baseUrl) {
        this.messages = messages;
        this.engine = engine;
        this.baseUrl = baseUrl;
    }

    /** The language an email is written in: Italian, or Spanish for anything else. */
    public static Locale languageOf(Locale requested) {
        return requested != null && "it".equals(requested.getLanguage()) ? Locale.ITALIAN
                : Locale.forLanguageTag("es");
    }

    public OutboundEmail compose(String to, Locale language, EmailContent content) {
        return new OutboundEmail(to, content.subject(), text(content), html(language, content));
    }

    private static String text(EmailContent content) {
        List<String> blocks = new ArrayList<>();
        blocks.add(content.greeting());
        blocks.add(content.message());
        if (content.hasButton()) {
            blocks.add(content.ctaUrl());
        }
        blocks.addAll(content.notes());
        return String.join("\n\n", blocks) + "\n";
    }

    private String html(Locale language, EmailContent content) {
        Context context = new Context(language);
        context.setVariable("language", language.getLanguage());
        context.setVariable("brand", messages.getMessage("mail.layout.brand", null, language));
        context.setVariable("logoAlt", messages.getMessage("mail.layout.logoAlt", null, language));
        context.setVariable("logoUrl", baseUrl.absolute(LOGO_PATH));
        context.setVariable("host", baseUrl.host());
        context.setVariable("greeting", content.greeting());
        context.setVariable("message", content.message());
        context.setVariable("ctaLabel", content.ctaLabel());
        context.setVariable("ctaUrl", content.ctaUrl());
        context.setVariable("notes", content.notes());
        return engine.process(TEMPLATE, context);
    }
}
