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
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

class ToneCopyTest {

    private static final List<String> BUNDLES = List.of("messages.properties", "messages_es.properties",
            "messages_it.properties");

    /** Placeholders every variant of a type must show, so no tone ever hides the real numbers. */
    private static final Map<String, List<String>> REQUIRED_ARGUMENTS = Map.of(
            Message.ABOVE_AVERAGE, List.of("{0}", "{1}"),
            Message.BELOW_AVERAGE, List.of("{0}", "{1}"),
            Message.RECURRING, List.of("{0}", "{1,number,", "{2}"),
            Message.TOP_CATEGORY, List.of("{0}", "{1}"),
            Message.OVER_BUDGET, List.of("{0}", "{1}", "{3}", "{4,number,"),
            Message.CUT_ABOVE_AVERAGE, List.of("{0}", "{1,number,", "{2}"),
            Message.BUDGET_WARNING, List.of(),
            Message.BUDGET_OVER, List.of());

    /** Slurs that must never appear in any tone: the insults stay about the spending. */
    private static final List<String> DENYLIST = List.of("puto", "puta", "trolo", "mogólico", "mogolico",
            "frocio", "froci", "ritardato", "ritardata", "mongoloide", "negro de mierda", "negra de mierda");

    private static Properties load(String bundle) throws Exception {
        Properties properties = new Properties();
        try (Reader reader = new InputStreamReader(
                ToneCopyTest.class.getClassLoader().getResourceAsStream(bundle), StandardCharsets.UTF_8)) {
            properties.load(reader);
        }
        return properties;
    }

    private static ResourceBundleMessageSource messageSource() {
        ResourceBundleMessageSource messageSource = new ResourceBundleMessageSource();
        messageSource.setBasename("messages");
        messageSource.setDefaultEncoding("UTF-8");
        messageSource.setFallbackToSystemLocale(false);
        return messageSource;
    }

    @Test
    void variant_isDeterministicAndInRange_andCoversThePool() {
        for (Tone tone : Tone.values()) {
            Set<Integer> seen = new HashSet<>();
            for (int month = 1; month <= 12; month++) {
                for (String type : Message.TYPES) {
                    YearMonth ym = YearMonth.of(2026, month);
                    for (int index = 0; index < ToneCopy.variants(tone); index++) {
                        int variant = ToneCopy.variant(ym, type, tone, index);
                        assertThat(variant).isBetween(1, ToneCopy.variants(tone));
                        assertThat(ToneCopy.variant(ym, type, tone, index)).isEqualTo(variant); // no flicker
                        seen.add(variant);
                    }
                }
            }
            assertThat(seen).hasSize(ToneCopy.variants(tone));
        }
        assertThat(ToneCopy.variants(Tone.ANGRY)).isGreaterThanOrEqualTo(8);
        assertThat(ToneCopy.variants(Tone.PASSIVE)).isGreaterThanOrEqualTo(5);
        assertThat(ToneCopy.variants(Tone.NORMAL)).isGreaterThanOrEqualTo(5);
        assertThat(ToneCopy.key(Message.ABOVE_AVERAGE, Tone.ANGRY, 7)).isEqualTo("insight.aboveAverage.angry.7");
    }

    @Test
    void page_neverRepeatsAVariant_forSameTypeItems_untilThePoolRunsOut_andIsStable() {
        ToneCopy copy = new ToneCopy(messageSource());
        YearMonth june = YearMonth.of(2026, 6);
        int items = 6;
        for (Locale locale : List.of(Locale.forLanguageTag("es"), Locale.forLanguageTag("it"))) {
            for (Tone tone : Tone.values()) {
                // Same category and number for all six, so only the template can tell two lines apart.
                List<String> first = sameTypeLines(copy.page(tone, june, locale), items);
                List<String> second = sameTypeLines(copy.page(tone, june, locale), items);
                assertThat(second).as("stable across calls, %s %s", locale, tone).isEqualTo(first);

                int pool = ToneCopy.variants(tone);
                assertThat(new HashSet<>(first)).as("%s %s", locale, tone).hasSize(Math.min(items, pool));
                if (pool >= items) {
                    assertThat(first).as("%s %s", locale, tone).doesNotHaveDuplicates();
                }

                ToneCopy.Page budgets = copy.page(tone, june, locale);
                List<String> labels = new ArrayList<>();
                for (int i = 0; i < items; i++) {
                    labels.add(budgets.budgetLabel(BudgetState.OVER, "Ocio"));
                }
                assertThat(new HashSet<>(labels)).as("%s %s", locale, tone).hasSize(Math.min(items, pool));
            }
        }
        assertThat(ToneCopy.variants(Tone.ANGRY)).isGreaterThanOrEqualTo(items);
    }

    private static List<String> sameTypeLines(ToneCopy.Page page, int items) {
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < items; i++) {
            lines.add(page.text(new Message(Message.ABOVE_AVERAGE, "Ocio", "Ocio", 25)));
        }
        return lines;
    }

    @Test
    void everyTypeToneAndVariant_existsInEveryLanguage_andIsValidMessageFormat() throws Exception {
        Set<String> expected = new HashSet<>();
        for (String type : Message.TYPES) {
            for (Tone tone : Tone.values()) {
                for (int variant = 1; variant <= ToneCopy.variants(tone); variant++) {
                    expected.add(ToneCopy.key(type, tone, variant));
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
    void everyVariant_keepsTheRealNumbers() throws Exception {
        assertThat(REQUIRED_ARGUMENTS.keySet()).containsExactlyInAnyOrderElementsOf(Message.TYPES);
        for (String bundle : BUNDLES) {
            Properties properties = load(bundle);
            for (String type : Message.TYPES) {
                for (Tone tone : Tone.values()) {
                    for (int variant = 1; variant <= ToneCopy.variants(tone); variant++) {
                        String key = ToneCopy.key(type, tone, variant);
                        String pattern = properties.getProperty(key);
                        assertThat(pattern).as("%s %s", bundle, key).isNotBlank();
                        for (String argument : REQUIRED_ARGUMENTS.get(type)) {
                            assertThat(pattern).as("%s %s", bundle, key).contains(argument);
                        }
                    }
                }
            }
        }
    }

    @Test
    void messageFiles_containNoSlurs() throws Exception {
        for (String bundle : BUNDLES) {
            Properties properties = load(bundle);
            for (String key : properties.stringPropertyNames()) {
                // Whole words only, so "computo" or "reputazione" do not trip "puto".
                String words = " " + properties.getProperty(key).toLowerCase(Locale.ROOT)
                        .replaceAll("[^\\p{L}]+", " ") + " ";
                for (String slur : DENYLIST) {
                    for (String form : List.of(slur, slur + "s", slur + "i", slur + "a", slur + "e")) {
                        assertThat(words).as("%s %s", bundle, key).doesNotContain(" " + form + " ");
                    }
                }
            }
        }
    }

    @Test
    void denylistCheck_catchesASlur() {
        String words = " " + "Sei un RITARDATO, hai speso troppo".toLowerCase(Locale.ROOT)
                .replaceAll("[^\\p{L}]+", " ") + " ";
        assertThat(words).contains(" ritardato ");
    }

    @Test
    void text_keepsTheNumbers_inEveryToneAndLanguage() {
        ToneCopy copy = new ToneCopy(messageSource());
        YearMonth june = YearMonth.of(2026, 6);
        Message over = new Message(Message.OVER_BUDGET, "Ocio", "Ocio", 123, new BigDecimal("150.00"), "EUR",
                new BigDecimal("35.00"));
        Message recurring = new Message(Message.RECURRING, "", 3, new BigDecimal("45.00"), "EUR");

        for (Locale locale : List.of(Locale.forLanguageTag("es"), Locale.forLanguageTag("it"))) {
            for (Tone tone : Tone.values()) {
                ToneCopy.Page page = copy.page(tone, june, locale);
                for (int i = 0; i < ToneCopy.variants(tone); i++) {
                    assertThat(page.text(over)).as("%s %s", locale, tone).contains("Ocio", "123%", "35,00", "EUR");
                    assertThat(page.text(recurring)).as("%s %s", locale, tone).contains("3", "45,00", "EUR");
                    assertThat(page.budgetLabel(BudgetState.OVER, "Ocio")).isNotBlank();
                    assertThat(page.budgetLabel(BudgetState.WARNING, "Ocio")).isNotBlank();
                }
            }
        }
        assertThat(copy.page(Tone.ANGRY, june, Locale.forLanguageTag("es")).budgetLabel(BudgetState.OK, "Ocio"))
                .isEqualTo("Dentro del presupuesto");
    }
}
