package com.misfinanzas.expensetracker.integration;

import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.extraction.ReceiptExtractionService;
import com.misfinanzas.expensetracker.repository.CategoryRepository;
import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.service.CategoryService;
import com.misfinanzas.expensetracker.support.Owners;
import com.misfinanzas.expensetracker.support.TestUsers;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The first visit follows the browser's language (Italian for any "it"
 * preference, Spanish otherwise); a choice made with the ES/IT switch is
 * remembered in the {@code lang} cookie and wins from then on.
 */
@SpringBootTest
@AutoConfigureMockMvc
class BrowserLanguageIntegrationTest {

    private static final String ITALIAN_LANDING = "Come funziona";
    private static final String SPANISH_LANDING = "Así funciona";
    private static final String ITALIAN_LOGIN = "<h1 class=\"page-title\">Accedi</h1>";
    private static final String SPANISH_LOGIN = "<h1 class=\"page-title\">Iniciar sesión</h1>";

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private ReceiptExtractionService receiptExtractor;

    @Autowired
    private UserRepository users;

    @Autowired
    private CategoryRepository categories;

    @Autowired
    private CategoryService categoryService;

    private String page(MockHttpServletRequestBuilder request) throws Exception {
        return mockMvc.perform(request).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    @Test
    void anItalianBrowserGetsTheLandingAndLoginPagesInItalian() throws Exception {
        assertThat(page(get("/").header("Accept-Language", "it-IT,it;q=0.9"))).contains(ITALIAN_LANDING)
                .contains("lang=\"it\"");
        assertThat(page(get("/login").header("Accept-Language", "it-IT"))).contains(ITALIAN_LOGIN);
    }

    @ParameterizedTest
    @ValueSource(strings = {"es-AR", "en-US,en;q=0.9", "es-ES"})
    void anyOtherBrowserLanguageGetsSpanish(String acceptLanguage) throws Exception {
        assertThat(page(get("/").header("Accept-Language", acceptLanguage))).contains(SPANISH_LANDING);
        assertThat(page(get("/login").header("Accept-Language", acceptLanguage))).contains(SPANISH_LOGIN);
    }

    @Test
    void theFirstSupportedLanguageInTheBrowsersOrderIsUsed() throws Exception {
        assertThat(page(get("/").header("Accept-Language", "fr, it;q=0.8"))).contains(ITALIAN_LANDING);
    }

    @Test
    void withoutAnAcceptLanguageHeaderThePageIsSpanish() throws Exception {
        assertThat(page(get("/"))).contains(SPANISH_LANDING);
    }

    @Test
    void theSwitchRemembersTheChoiceInACookieThatWinsOverTheBrowser() throws Exception {
        MockHttpServletResponse switched = mockMvc.perform(post("/locale/it").with(csrf()).header("Referer", "http://localhost/login"))
                .andExpect(status().is3xxRedirection()).andReturn().getResponse();

        Cookie cookie = switched.getCookie("lang");
        assertThat(cookie).isNotNull();
        assertThat(cookie.getValue()).isEqualTo("it");
        assertThat(cookie.isHttpOnly()).isTrue();
        assertThat(cookie.getPath()).isEqualTo("/");
        assertThat(cookie.getMaxAge()).isEqualTo(365 * 24 * 60 * 60);
        assertThat(switched.getHeader("Set-Cookie")).contains("SameSite=Lax");

        assertThat(page(get("/login").header("Accept-Language", "es-ES").cookie(new Cookie("lang", "it"))))
                .contains(ITALIAN_LOGIN);
    }

    @Test
    void theLangParameterIsRememberedToo() throws Exception {
        MockHttpServletResponse response = mockMvc.perform(get("/login").param("lang", "it"))
                .andExpect(status().isOk()).andReturn().getResponse();

        assertThat(response.getContentAsString()).contains(ITALIAN_LOGIN);
        assertThat(response.getCookie("lang")).isNotNull();
        assertThat(response.getCookie("lang").getValue()).isEqualTo("it");
    }

    @Test
    void anInvalidCookieValueFallsBackToTheBrowserLanguage() throws Exception {
        assertThat(page(get("/login").header("Accept-Language", "it-IT").cookie(new Cookie("lang", "fr"))))
                .contains(ITALIAN_LOGIN);
        assertThat(page(get("/login").header("Accept-Language", "es-AR").cookie(new Cookie("lang", "xx"))))
                .contains(SPANISH_LOGIN);
    }

    private java.util.List<String> categoryNames(long userId) {
        return categories.findByUserIdOrderByDisplayNameAsc(userId).stream().map(Category::getDisplayName).toList();
    }

    @Test
    @Transactional
    void theSwitchTranslatesTheSignedInAccountsDefaultCategories() throws Exception {
        long owner = Owners.create(users, "switch-language@example.com");
        categoryService.seedDefaultsIfEmpty(owner, Locale.ITALIAN);
        categoryService.create(owner, "Animali");

        mockMvc.perform(post("/locale/es").with(csrf()).with(user(TestUsers.principal(owner))))
                .andExpect(status().is3xxRedirection());

        assertThat(categoryNames(owner)).contains("Supermercado", "Otros", "Animali").doesNotContain("Spesa", "Altro");
    }

    @Test
    @Transactional
    void anAnonymousSwitchChangesNoCategories() throws Exception {
        long owner = Owners.create(users, "switch-language-anonymous@example.com");
        categoryService.seedDefaultsIfEmpty(owner, Locale.ITALIAN);

        mockMvc.perform(post("/locale/es").with(csrf())).andExpect(status().is3xxRedirection());

        assertThat(categoryNames(owner)).contains("Spesa", "Altro").doesNotContain("Supermercado");
    }

    @Test
    @Transactional
    void aSwitchWithoutTheCsrfTokenIsRefusedAndChangesNothing() throws Exception {
        long owner = Owners.create(users, "switch-language-csrf@example.com");
        categoryService.seedDefaultsIfEmpty(owner, Locale.ITALIAN);

        MockHttpServletResponse refused = mockMvc.perform(post("/locale/es").with(user(TestUsers.principal(owner))))
                .andExpect(status().isForbidden()).andReturn().getResponse();

        assertThat(refused.getCookie("lang")).isNull();
        assertThat(categoryNames(owner)).contains("Spesa").doesNotContain("Supermercado");
    }

    @Test
    @Transactional
    void theSwitchCannotBeTriggeredByAGetLink() throws Exception {
        long owner = Owners.create(users, "switch-language-get@example.com");
        categoryService.seedDefaultsIfEmpty(owner, Locale.ITALIAN);

        MockHttpServletResponse response = mockMvc.perform(get("/locale/es").with(user(TestUsers.principal(owner))))
                .andExpect(status().isMethodNotAllowed()).andReturn().getResponse();

        assertThat(response.getCookie("lang")).isNull();
        assertThat(categoryNames(owner)).contains("Spesa").doesNotContain("Supermercado");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @ValueSource(strings = {"/login", "/register", "/reset"})
    void anAnonymousVisitorGetsASelectorThatPostsWithTheCsrfTokenAndCanSwitch(String path) throws Exception {
        org.springframework.mock.web.MockHttpSession session = new org.springframework.mock.web.MockHttpSession();
        String html = mockMvc.perform(get(path).session(session)).andReturn().getResponse().getContentAsString();

        for (String lang : new String[] {"es", "it"}) {
            int form = html.indexOf("action=\"/locale/" + lang + "\"");
            assertThat(form).as("the %s form", lang).isPositive();
            String body = html.substring(html.lastIndexOf("<form", form), html.indexOf("</form>", form));
            assertThat(body).contains("method=\"post\"").containsPattern("name=\"_csrf\"\s+value=\"[^\"]+\"")
                    .containsPattern("<button\s+type=\"submit\"");
        }
        assertThat(html).doesNotContain("href=\"/locale/");
        java.util.regex.Matcher token = java.util.regex.Pattern
                .compile("action=\"/locale/it\"[^>]*>\s*<input type=\"hidden\" name=\"_csrf\"\s+value=\"([^\"]+)\"")
                .matcher(html);
        assertThat(token.find()).as("the CSRF token of the IT form").isTrue();

        MockHttpServletResponse switched = mockMvc.perform(post("/locale/it").session(session)
                        .param("_csrf", token.group(1)).header("Referer", "http://localhost" + path))
                .andExpect(status().is3xxRedirection()).andReturn().getResponse();

        assertThat(switched.getRedirectedUrl()).isEqualTo(path);
        assertThat(switched.getCookie("lang").getValue()).isEqualTo("it");
    }

    /**
     * The landing and the privacy notice promise "no forms on this page" and must not open a session for every
     * anonymous visitor (bots included): their selector is two plain {@code ?lang=} links, remembered in the
     * same cookie as the POST switch.
     */
    @org.junit.jupiter.params.ParameterizedTest
    @ValueSource(strings = {"/", "/privacidad"})
    void pagesWithoutAFormSwitchWithPlainLinksAndOpenNoSession(String path) throws Exception {
        org.springframework.test.web.servlet.MvcResult result = mockMvc.perform(get(path))
                .andExpect(status().isOk()).andReturn();
        String html = result.getResponse().getContentAsString();

        assertThat(html).doesNotContain("<form").doesNotContain("_csrf")
                .contains("href=\"" + path + "?lang=es\"").contains("href=\"" + path + "?lang=it\"");
        assertThat(result.getRequest().getSession(false)).isNull();
        assertThat(result.getResponse().getCookie("JSESSIONID")).isNull();

        org.springframework.test.web.servlet.MvcResult switched = mockMvc.perform(get(path).param("lang", "it"))
                .andExpect(status().isOk()).andReturn();

        assertThat(switched.getResponse().getCookie("lang").getValue()).isEqualTo("it");
        assertThat(switched.getResponse().getCookie("lang").getMaxAge()).isEqualTo(365 * 24 * 60 * 60);
        assertThat(switched.getResponse().getContentAsString()).contains("lang=\"it\"").doesNotContain("<form");
        assertThat(switched.getRequest().getSession(false)).isNull();
    }
}
