package com.misfinanzas.expensetracker.service;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.ClassPathResource;

import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class DefaultCategoriesTest {

    @Test
    void spanishIsTheDefaultSet() {
        assertThat(DefaultCategories.namesFor(Locale.forLanguageTag("es"))).containsExactly("Vivienda", "Suministros",
                "Supermercado", "Restaurantes", "Transporte", "Salud", "Ocio", "Ropa", "Suscripciones", "Educación",
                "Regalos", "Otros");
    }

    @Test
    void italianAccountsGetTheItalianSet() {
        assertThat(DefaultCategories.namesFor(Locale.ITALIAN)).containsExactly("Casa", "Utenze", "Spesa",
                "Ristoranti", "Trasporti", "Salute", "Svago", "Abbigliamento", "Abbonamenti", "Istruzione", "Regali",
                "Altro");
        assertThat(DefaultCategories.namesFor(Locale.forLanguageTag("it-CH")))
                .isEqualTo(DefaultCategories.namesFor(Locale.ITALIAN));
    }

    @Test
    void anyOtherOrUnknownLocaleFallsBackToSpanish() {
        List<String> spanish = DefaultCategories.namesFor(Locale.forLanguageTag("es"));
        assertThat(DefaultCategories.namesFor(Locale.ENGLISH)).isEqualTo(spanish);
        assertThat(DefaultCategories.namesFor(null)).isEqualTo(spanish);
    }

    @Test
    void everySetHasTwelveNamesWithDistinctNormalizedKeys() {
        for (Locale locale : new Locale[] {Locale.forLanguageTag("es"), Locale.ITALIAN}) {
            List<String> names = DefaultCategories.namesFor(locale);
            assertThat(names).hasSize(12);
            assertThat(names.stream().map(CategoryNormalizer::normalize).distinct()).hasSize(12);
        }
    }

    /** Insights match discretionary categories by normalized key, so both languages' names must be listed. */
    @Test
    void theInsightsDiscretionaryDefaultCoversTheDiscretionaryDefaultsOfBothLanguages() {
        YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new ClassPathResource("application.yml"));
        String value = yaml.getObject().getProperty("insights.discretionary-categories");
        String defaults = value.substring(value.indexOf(':') + 1, value.length() - 1);
        List<String> keys = Stream.of(defaults.split(",")).map(CategoryNormalizer::normalize).toList();

        assertThat(keys).containsExactlyInAnyOrder("restaurantes", "ocio", "ropa", "suscripciones",
                "ristoranti", "svago", "abbigliamento", "abbonamenti");
        List<String> defaultKeys = Stream.concat(DefaultCategories.namesFor(Locale.forLanguageTag("es")).stream(),
                DefaultCategories.namesFor(Locale.ITALIAN).stream()).map(CategoryNormalizer::normalize).toList();
        assertThat(defaultKeys).containsAll(keys);
    }
}
