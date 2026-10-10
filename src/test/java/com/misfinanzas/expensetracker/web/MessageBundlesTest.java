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
                .isEqualTo("Demasiados intentos. Espera 15 minutos e inténtalo de nuevo.");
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
