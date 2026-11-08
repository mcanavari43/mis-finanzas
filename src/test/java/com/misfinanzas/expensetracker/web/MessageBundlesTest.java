package com.misfinanzas.expensetracker.web;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.support.ResourceBundleMessageSource;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/** The three message bundles stay in sync, and validation codes raised in code are translated. */
class MessageBundlesTest {

    private static final String[] BUNDLES = {"messages.properties", "messages_es.properties", "messages_it.properties"};

    @Test
    void allBundles_defineTheSameKeys() throws IOException {
        Set<String> reference = load(BUNDLES[0]).stringPropertyNames();
        for (String bundle : BUNDLES) {
            assertThat(load(bundle).stringPropertyNames()).as(bundle).isEqualTo(reference);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"messages.properties", "messages_es.properties", "messages_it.properties"})
    void categoryRequired_isDefinedInEveryBundle(String bundle) throws IOException {
        assertThat(load(bundle).getProperty("category.required")).as(bundle).isNotBlank();
    }

    private static final String[] EMAIL_KEYS = {"mail.layout.brand", "mail.layout.logoAlt", "mail.reset.subject",
            "mail.reset.greeting", "mail.reset.message", "mail.reset.cta", "mail.reset.note.expiry",
            "mail.reset.note.ignore", "mail.passwordChanged.subject", "mail.passwordChanged.greeting",
            "mail.passwordChanged.message", "mail.passwordChanged.cta", "mail.passwordChanged.note.wasYou",
            "mail.passwordChanged.note.notYou", "mail.invitation.subject", "mail.invitation.greeting",
            "mail.invitation.message", "mail.invitation.cta", "mail.invitation.note.expiry",
            "mail.invitation.note.ignore", "admin.issued.sendMail", "admin.issued.sendMail.to",
            "admin.invitations.email.sentNotice", "admin.invitations.email.failed",
            "admin.invitations.email.invalid", "admin.invitations.email.unavailable", "privacy.serviceEmails.heading",
            "privacy.serviceEmails.changed", "privacy.serviceEmails.invitation", "privacy.serviceEmails.nothingElse",
            "reset.token.invalid", "reset.token.requestNew", "admin.invitations.email.throttled"};

    @ParameterizedTest
    @ValueSource(strings = {"messages.properties", "messages_es.properties", "messages_it.properties"})
    void emailCopy_isDefinedInEveryBundle(String bundle) throws IOException {
        Properties properties = load(bundle);
        for (String key : EMAIL_KEYS) {
            assertThat(properties.getProperty(key)).as(bundle + " " + key).isNotBlank();
        }
    }

    @Test
    void emailCopy_followsTheVoseoAndEnlaceRuleInSpanishAndIsItalianInItalian() throws IOException {
        Properties es = load("messages_es.properties");
        Properties it = load("messages_it.properties");

        assertThat(es.getProperty("mail.reset.message")).contains("enlace").contains("Abrí");
        assertThat(es.getProperty("mail.reset.note.ignore")).contains("ignorá");
        assertThat(it.getProperty("mail.reset.message")).contains("link");
        assertThat(it.getProperty("mail.reset.note.ignore")).contains("l'hai chiesto").doesNotContain("''");
    }

    /**
     * Spring runs MessageFormat only on messages that take arguments: there {@code ''} is one apostrophe and a lone
     * {@code '} would swallow text; without arguments the text is printed as written, so {@code ''} would show twice.
     */
    @ParameterizedTest
    @ValueSource(strings = {"messages.properties", "messages_es.properties", "messages_it.properties"})
    void adminHomeCopy_escapesApostrophesOnlyWhereTheMessageTakesArguments(String bundle) throws IOException {
        Properties properties = load(bundle);
        for (String key : properties.stringPropertyNames()) {
            if (!key.startsWith("admin.home.")) {
                continue;
            }
            String text = properties.getProperty(key);
            if (text.contains("{")) {
                assertThat(text.replace("''", "")).as(bundle + " " + key).doesNotContain("'");
            } else {
                assertThat(text).as(bundle + " " + key).doesNotContain("''");
            }
        }
    }

    @Test
    void resetUsedActivityText_isNeutralBecauseTheLinkMayHaveBeenRequestedByTheOwnerHimself() {
        ResourceBundleMessageSource messages = new ResourceBundleMessageSource();
        messages.setBasename("messages");
        messages.setDefaultEncoding("UTF-8");
        messages.setFallbackToSystemLocale(false);
        Object[] args = {null, "ana@example.com", null, null};

        assertThat(messages.getMessage("admin.activity.text.RESET_USED", args, Locale.forLanguageTag("es")))
                .isEqualTo("ana@example.com restableció su contraseña con un enlace de restablecimiento")
                .doesNotContain("tu enlace");
        assertThat(messages.getMessage("admin.activity.text.RESET_USED", args, Locale.ITALIAN))
                .isEqualTo("ana@example.com ha reimpostato la password con un link di reimpostazione")
                .doesNotContain("tuo");
    }

    @Test
    void categoryRequired_isLocalized_notTheEnglishFallback() {
        ResourceBundleMessageSource messages = new ResourceBundleMessageSource();
        messages.setBasename("messages");
        messages.setDefaultEncoding("UTF-8");
        messages.setFallbackToSystemLocale(false);

        String fallback = "Category is required for an expense";
        String es = messages.getMessage("category.required", null, fallback, Locale.forLanguageTag("es"));
        String it = messages.getMessage("category.required", null, fallback, Locale.forLanguageTag("it"));

        assertThat(es).isEqualTo("La categoría es obligatoria para un gasto.");
        assertThat(it).isEqualTo("La categoria è obbligatoria per una spesa.");
    }

    @Test
    void loginLocked_isLocalizedAndTakesTheWaitInMinutes() {
        ResourceBundleMessageSource messages = new ResourceBundleMessageSource();
        messages.setBasename("messages");
        messages.setDefaultEncoding("UTF-8");
        messages.setFallbackToSystemLocale(false);

        for (String tag : new String[] {"es", "it"}) {
            assertThat(messages.getMessage("login.locked", new Object[] {15}, Locale.forLanguageTag(tag)))
                    .as(tag).contains("15").isNotEqualTo(messages.getMessage("login.error", null, Locale.forLanguageTag(tag)));
        }
        assertThat(messages.getMessage("login.locked", new Object[] {15}, Locale.forLanguageTag("es")))
                .isEqualTo("Demasiados intentos. Esperá 15 minutos e intentalo de nuevo.");
    }

    @Test
    void transactionDescription_isCalledDescriptionEverywhere_notConceptOrMerchant() throws IOException {
        Properties es = load("messages_es.properties");
        Properties it = load("messages_it.properties");
        assertThat(load("messages.properties").getProperty("confirm.concept")).isEqualTo("Descripción");
        assertThat(es.getProperty("confirm.concept")).isEqualTo("Descripción");
        assertThat(es.getProperty("confirm.concept.placeholder"))
                .isEqualTo("Ej.: Supermercado Coop, alquiler, cena con amigos");
        assertThat(it.getProperty("confirm.concept")).isEqualTo("Descrizione");
        assertThat(it.getProperty("confirm.concept.placeholder"))
                .isEqualTo("Es.: Supermercato Coop, affitto, cena con amici");
        for (String key : new String[] {"landing.step.scan.text", "landing.step.scan.alt"}) {
            assertThat(es.getProperty(key)).as(key).contains("descripción").doesNotContain("comercio");
            assertThat(it.getProperty(key)).as(key).contains("descrizione").doesNotContain("esercente");
        }
    }

    /** The Categories page always passes one argument, so these go through MessageFormat (apostrophes doubled). */
    @Test
    void categoryPageMessagesFormatWithTheirArgumentInEveryLanguage() {
        ResourceBundleMessageSource messages = new ResourceBundleMessageSource();
        messages.setBasename("messages");
        messages.setDefaultEncoding("UTF-8");
        messages.setFallbackToSystemLocale(false);

        for (String tag : new String[] {"es", "it"}) {
            Locale locale = Locale.forLanguageTag(tag);
            for (String key : new String[] {"categories.created", "categories.renamed", "categories.merged",
                    "categories.create.duplicate", "categories.rename.conflict", "categories.merge.same",
                    "categories.delete.inUse", "categories.merge.confirm", "categories.delete.confirm"}) {
                assertThat(messages.getMessage(key, new Object[] {"Ocio"}, locale)).as(tag + " " + key)
                        .contains("«Ocio»").doesNotContain("{0}");
            }
            for (String key : new String[] {"categories.deleted", "categories.merge.targetRequired",
                    "categories.name.required", "categories.name.tooLong"}) {
                assertThat(messages.getMessage(key, new Object[] {null}, locale)).as(tag + " " + key)
                        .doesNotContain("{").doesNotContain("''");
            }
        }
        assertThat(messages.getMessage("categories.delete.inUse", new Object[] {"Ocio"}, Locale.ITALIAN))
                .contains("un'altra categoria");
        assertThat(messages.getMessage("categories.transactionCount", new Object[] {0}, Locale.forLanguageTag("es")))
                .isEqualTo("Sin movimientos");
        assertThat(messages.getMessage("categories.transactionCount", new Object[] {1}, Locale.forLanguageTag("es")))
                .isEqualTo("1 movimiento");
        assertThat(messages.getMessage("categories.transactionCount", new Object[] {12}, Locale.ITALIAN))
                .isEqualTo("12 movimenti");
    }

    private static Properties load(String bundle) throws IOException {
        Properties properties = new Properties();
        try (InputStream in = MessageBundlesTest.class.getResourceAsStream("/" + bundle)) {
            assertThat(in).as(bundle).isNotNull();
            properties.load(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
        return properties;
    }
}
