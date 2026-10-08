package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.service.InsightsService.BudgetState;
import com.misfinanzas.expensetracker.service.InsightsService.Message;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.ResourceBundleMessageSource;

import java.io.InputStreamReader;
import java.io.Reader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.text.MessageFormat;
import java.time.YearMonth;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

class ToneCopyTest {

    private static final List<String> BUNDLES = List.of("messages.properties", "messages_es.properties",
            "messages_it.properties");

    private static Properties load(String bundle) throws Exception {
        Properties properties = new Properties();
        try (Reader reader = new InputStreamReader(
                ToneCopyTest.class.getClassLoader().getResourceAsStream(bundle), StandardCharsets.UTF_8)) {
            properties.load(reader);
        }
        return properties;
    }

    @Test
    void variant_isDeterministicAndInRange_andVariesAcrossMonthsAndSubjects() {
        Set<Integer> seen = new HashSet<>();
        for (int month = 1; month <= 12; month++) {
            for (String subject : List.of("Ocio", "Restaurantes", "Supermercado", "Ropa", "")) {
                for (String type : Message.TYPES) {
                    YearMonth ym = YearMonth.of(2026, month);
                    int variant = ToneCopy.variant(ym, subject, type);
                    assertThat(variant).isBetween(1, ToneCopy.VARIANTS);
                    assertThat(ToneCopy.variant(ym, subject, type)).isEqualTo(variant); // no flicker
                    seen.add(variant);
                }
            }
        }
        assertThat(seen).containsExactlyInAnyOrder(1, 2, 3);
        assertThat(ToneCopy.key(Message.ABOVE_AVERAGE, Tone.ANGRY, YearMonth.of(2026, 6), "Ocio"))
                .matches("insight\\.aboveAverage\\.angry\\.[1-3]");
    }

    @Test
    void everyTypeToneAndVariant_existsInEveryLanguage_andIsValidMessageFormat() throws Exception {
        Set<String> expected = new HashSet<>();
        for (String type : Message.TYPES) {
            for (Tone tone : Tone.values()) {
                for (int variant = 1; variant <= ToneCopy.VARIANTS; variant++) {
                    expected.add("insight." + type + "." + tone.key() + "." + variant);
                }
            }
        }
        for (String bundle : BUNDLES) {
            Properties properties = load(bundle);
            Set<String> insightKeys = properties.stringPropertyNames().stream()
                    .filter(key -> key.startsWith("insight."))
                    .collect(Collectors.toSet());
            assertThat(insightKeys).as(bundle).isEqualTo(expected);
            for (String key : expected) {
                // Arguments are always passed, so every pattern must parse as MessageFormat.
                new MessageFormat(properties.getProperty(key), Locale.ROOT);
            }
            assertThat(properties.stringPropertyNames())
                    .contains("tone.switch", "tone.passive", "tone.normal", "tone.angry");
        }
    }

    @Test
    void text_keepsTheNumbers_inEveryToneAndLanguage() {
        ResourceBundleMessageSource messageSource = new ResourceBundleMessageSource();
        messageSource.setBasename("messages");
        messageSource.setDefaultEncoding("UTF-8");
        messageSource.setFallbackToSystemLocale(false);
        ToneCopy copy = new ToneCopy(messageSource);
        YearMonth june = YearMonth.of(2026, 6);
        Message over = new Message(Message.OVER_BUDGET, "Ocio", "Ocio", 123, new BigDecimal("150.00"), "EUR",
                new BigDecimal("35.00"));
        Message recurring = new Message(Message.RECURRING, "", 3, new BigDecimal("45.00"), "EUR");

        for (Locale locale : List.of(Locale.forLanguageTag("es"), Locale.forLanguageTag("it"))) {
            for (Tone tone : Tone.values()) {
                String overText = copy.text(over, tone, june, locale);
                assertThat(overText).as("%s %s", locale, tone).contains("Ocio").containsAnyOf("123%", "150,00", "35,00");
                assertThat(copy.text(recurring, tone, june, locale)).contains("45,00", "EUR");
                assertThat(copy.budgetLabel(BudgetState.OVER, "Ocio", tone, june, locale)).isNotBlank();
                assertThat(copy.budgetLabel(BudgetState.WARNING, "Ocio", tone, june, locale)).isNotBlank();
            }
        }
        assertThat(copy.budgetLabel(BudgetState.OK, "Ocio", Tone.ANGRY, june, Locale.forLanguageTag("es")))
                .isEqualTo("Dentro del presupuesto");
    }
}
