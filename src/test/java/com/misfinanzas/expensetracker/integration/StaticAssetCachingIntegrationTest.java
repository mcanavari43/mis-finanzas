package com.misfinanzas.expensetracker.integration;

import com.misfinanzas.expensetracker.extraction.ReceiptExtractionService;
import com.misfinanzas.expensetracker.support.TestUsers;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Browser caching and compression of the static files, against the real embedded server (Spring Security writes
 * its cache headers only when the response is committed, and gzip is Tomcat's): files under a content-hashed URL
 * are cached for a year, files under a fixed URL are revalidated, and pages, errors and misses keep no-store.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
class StaticAssetCachingIntegrationTest {

    private static final String LONG_CACHE = "max-age=31536000, public, immutable";
    private static final String NO_STORE = "no-cache, no-store, max-age=0, must-revalidate";
    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    private static final Pattern HASHED_ASSET =
            Pattern.compile("(?:src|href|srcset)=\"(/(?:css|js|landing)/[^\"]+-[0-9a-f]{32}\\.[a-z]+)\"");

    @LocalServerPort
    private int port;

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private ReceiptExtractionService receiptExtractor;

    private final HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(TIMEOUT).build();

    @Test
    void theHashedUrlsThePagesReference_areCachedForAYear() throws Exception {
        List<String> assets = hashedAssetsOf(fetch("/", "text/html", null).body());
        assets.addAll(hashedAssetsOf(mockMvc.perform(get("/dashboard").with(user(TestUsers.principal(1))))
                .andReturn().getResponse().getContentAsString()));
        assertThat(assets).as("hashed stylesheet, scripts, Chart.js and a landing screenshot")
                .anyMatch(path -> path.startsWith("/css/app-"))
                .anyMatch(path -> path.startsWith("/js/app-"))
                .anyMatch(path -> path.startsWith("/js/vendor/chart.umd-"))
                .anyMatch(path -> path.startsWith("/landing/"));

        for (String asset : assets) {
            HttpResponse<String> response = fetch(asset, "*/*", null);
            assertThat(response.statusCode()).as(asset).isEqualTo(200);
            assertThat(response.headers().allValues("Cache-Control")).as(asset).containsExactly(LONG_CACHE);
            assertThat(response.headers().firstValue("Pragma")).as(asset).isEmpty();
            assertThat(response.headers().firstValue("Expires")).as(asset).isEmpty();
        }
    }

    /**
     * A browser that revalidates a cached hashed file (a forced reload, an expired entry) must get the long cache
     * back: a 304 carrying Security's no-store would be merged into the stored entry and evict it.
     */
    @Test
    void revalidatingAHashedUrl_keepsTheLongCache() throws Exception {
        List<String> assets = hashedAssetsOf(fetch("/login", "text/html", null).body());
        assertThat(assets).anyMatch(path -> path.startsWith("/css/")).anyMatch(path -> path.startsWith("/js/"));

        for (String asset : assets) {
            HttpResponse<String> first = fetch(asset, "*/*", null);
            String lastModified = first.headers().firstValue("Last-Modified").orElse("Thu, 01 Jan 2099 00:00:00 GMT");
            String etag = first.headers().firstValue("ETag").orElseThrow();
            for (String[] condition : new String[][] {{"If-Modified-Since", lastModified}, {"If-None-Match", etag}}) {
                HttpResponse<String> revalidated = send(HttpRequest.newBuilder(uri(asset))
                        .header(condition[0], condition[1]));
                assertThat(revalidated.statusCode()).as("%s %s", asset, condition[0]).isIn(200, 304);
                assertThat(revalidated.headers().allValues("Cache-Control")).as("%s %s", asset, condition[0])
                        .containsExactly(LONG_CACHE);
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"/css/app.css", "/js/app.js", "/js/vendor/chart.umd.js", "/landing/scan-light.webp"})
    void thePlainNameOfAHashedFile_isStillServedButNeverCached(String path) throws Exception {
        HttpResponse<String> response = fetch(path, "*/*", null);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().allValues("Cache-Control")).containsExactly(NO_STORE);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/manifest.webmanifest", "/icons/icon.svg", "/icons/icon-192.png"})
    void fixedUrlFiles_areRevalidatedEachTime(String path) throws Exception {
        HttpResponse<String> response = fetch(path, "*/*", null);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().allValues("Cache-Control")).containsExactly("no-cache");
        String lastModified = response.headers().firstValue("Last-Modified").orElseThrow();

        HttpResponse<String> revalidated = send(HttpRequest.newBuilder(uri(path))
                .header("If-Modified-Since", lastModified));
        assertThat(revalidated.statusCode()).isEqualTo(304);
        assertThat(revalidated.headers().allValues("Cache-Control")).containsExactly("no-cache");
    }

    @ParameterizedTest
    @ValueSource(strings = {"/css/nope.css", "/js/nope-0123456789abcdef0123456789abcdef.js", "/landing/nope.png",
            "/icons/nope.png"})
    void anUnknownStaticPath_isA404ThatIsNeverCached(String path) throws Exception {
        HttpResponse<String> response = fetch(path, "text/html", null);

        assertThat(response.statusCode()).isEqualTo(404);
        assertThat(response.headers().allValues("Cache-Control")).containsExactly(NO_STORE);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/", "/login"})
    void publicPages_areNeverCached(String path) throws Exception {
        HttpResponse<String> response = fetch(path, "text/html", null);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().allValues("Cache-Control")).containsExactly(NO_STORE);
    }

    @Test
    void aSignedInPage_isNeverCached() throws Exception {
        mockMvc.perform(get("/dashboard").with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andExpect(header().stringValues("Cache-Control", NO_STORE));
    }

    @Test
    void staticTextFiles_areGzipped_butPagesAreNot() throws Exception {
        String stylesheet = hashedAssetsOf(fetch("/login", "text/html", null).body()).stream()
                .filter(path -> path.startsWith("/css/")).findFirst().orElseThrow();
        for (String path : new String[] {stylesheet, "/js/app.js", "/js/vendor/chart.umd.js"}) {
            HttpHeaders headers = fetch(path, "*/*", "gzip").headers();
            assertThat(headers.firstValue("Content-Encoding")).as(path).contains("gzip");
            assertThat(headers.allValues("Vary")).as(path).anySatisfy(vary -> assertThat(vary).containsIgnoringCase("Accept-Encoding"));
        }
        assertThat(fetch(stylesheet, "*/*", "gzip").headers().allValues("Cache-Control")).containsExactly(LONG_CACHE);
        for (String path : new String[] {"/", "/login"}) {
            assertThat(fetch(path, "text/html", "gzip").headers().firstValue("Content-Encoding")).as(path).isEmpty();
        }
    }

    private static List<String> hashedAssetsOf(String html) {
        List<String> paths = new ArrayList<>();
        Matcher matcher = HASHED_ASSET.matcher(html);
        while (matcher.find()) {
            paths.add(matcher.group(1));
        }
        return paths;
    }

    private HttpResponse<String> fetch(String path, String accept, String acceptEncoding) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(uri(path)).header("Accept", accept);
        if (acceptEncoding != null) {
            request.header("Accept-Encoding", acceptEncoding);
        }
        return send(request);
    }

    private HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
        // ISO-8859-1 never fails on binary or gzipped bodies; only headers are checked for those.
        return http.send(request.timeout(TIMEOUT).GET().build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.ISO_8859_1));
    }

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }
}
