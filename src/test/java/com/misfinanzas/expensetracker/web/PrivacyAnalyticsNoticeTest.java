package com.misfinanzas.expensetracker.web;

import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.context.MessageSourceAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.web.servlet.MockMvc;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * The privacy notice discloses the usage statistics in every bundle, whether or not analytics is configured. There
 * is no English bundle in the repository ({@code messages.properties} is the Spanish default), so the three files
 * are the default, {@code _es} and {@code _it}.
 */
@WebMvcTest(PrivacyController.class)
@AutoConfigureMockMvc(addFilters = false)
@ImportAutoConfiguration(MessageSourceAutoConfiguration.class)
class PrivacyAnalyticsNoticeTest {

    @Autowired
    private MockMvc mockMvc;

    private static Set<String> analyticsKeys(String bundle) throws IOException {
        Properties properties = new Properties();
        try (var reader = new InputStreamReader(new ClassPathResource(bundle).getInputStream(),
                StandardCharsets.UTF_8)) {
            properties.load(reader);
        }
        return properties.stringPropertyNames().stream().filter(key -> key.startsWith("privacy.analytics."))
                .collect(Collectors.toCollection(TreeSet::new));
    }

    @Test
    void allThreeBundlesDefineTheSameAnalyticsKeys() throws IOException {
        Set<String> defaults = analyticsKeys("messages.properties");

        assertThat(defaults).hasSizeGreaterThanOrEqualTo(7);
        assertThat(analyticsKeys("messages_es.properties")).isEqualTo(defaults);
        assertThat(analyticsKeys("messages_it.properties")).isEqualTo(defaults);
    }

    private String page(Cookie lang) throws Exception {
        var request = get("/privacidad");
        if (lang != null) {
            request = request.cookie(lang);
        }
        return mockMvc.perform(request).andReturn().getResponse().getContentAsString();
    }

    @Test
    void theDefaultAndSpanishNoticesDescribeTheStatisticsAndNoLongerDenyAnalytics() throws Exception {
        for (Cookie lang : new Cookie[] {null, new Cookie("lang", "es")}) {
            assertThat(page(lang))
                    .contains("Estadísticas de uso")
                    .contains("Umami")
                    .contains("alojada en nuestro propio servidor")
                    .contains("no se usan cookies ni almacenamiento del navegador")
                    .contains("sin fragmento de la dirección")
                    .contains("etiquetas de campaña utm_")
                    .contains("ningún otro dato")
                    .contains("Nunca se registran datos personales ni financieros")
                    .contains("Las direcciones IP no se guardan")
                    .contains("No rastrear")
                    .contains("Las pantallas de administración no se miden")
                    .doesNotContain("analítica ni rastreadores");
        }
    }

    @Test
    void theItalianNoticeDescribesTheStatistics() throws Exception {
        assertThat(page(new Cookie("lang", "it")))
                .contains("Statistiche di utilizzo")
                .contains("Umami")
                .contains("ospitato sul nostro server")
                .contains("non si usano cookie né memoria del browser")
                .contains("senza frammento dell&#39;indirizzo")
                .contains("tag di campagna utm_")
                .contains("nessun altro dato")
                .contains("Non vengono mai registrati dati personali o finanziari")
                .contains("Gli indirizzi IP non vengono salvati")
                .contains("Do Not Track")
                .contains("Le schermate di amministrazione non vengono misurate")
                .doesNotContain("strumenti di analisi né tracker");
    }
}
