package com.misfinanzas.expensetracker.config;

import com.misfinanzas.expensetracker.security.CurrentUserIdArgumentResolver;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.misfinanzas.expensetracker.web.IngestErrorResolver;
import com.misfinanzas.expensetracker.web.IngestRequestReader;
import com.misfinanzas.expensetracker.web.LanguageCookieLocaleResolver;
import org.springframework.boot.web.server.MimeMappings;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.boot.web.servlet.server.ConfigurableServletWebServerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.servlet.LocaleResolver;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.i18n.LocaleChangeInterceptor;
import org.springframework.web.servlet.resource.VersionResourceResolver;

import java.util.List;

/**
 * Wires locale resolution (spec: "Multi-Locale UI"): the first visit follows
 * the browser's Accept-Language (Italian or Spanish, Spanish by default), and a
 * choice made with the ES/IT switch is remembered across sessions in the
 * {@code lang} cookie (see {@link LanguageCookieLocaleResolver}).
 */
@Configuration
public class WebConfig implements WebMvcConfigurer {

    /**
     * Static folders served under content-hashed URLs ({@code /css/app-<md5>.css}, rewritten in templates via
     * {@code @{...}}), so browsers and the iOS home-screen app never keep a stale copy after a deploy, and may
     * therefore cache them for a year (see {@link HashedAssetCacheResolver}). The manifest and icons keep fixed
     * URLs (the installed PWA and the manifest point at them), so Boot's default handler serves them with the
     * revalidating policy in application.yml.
     */
    static final List<String> HASHED_ASSET_FOLDERS = List.of("css", "js", "landing");

    @Bean
    public LocaleResolver localeResolver() {
        return new LanguageCookieLocaleResolver();
    }

    /** Reads the body of an ingest request (spec R13) on its own copy of the application's mapper. */
    @Bean
    public IngestRequestReader ingestRequestReader(ObjectMapper objectMapper) {
        return new IngestRequestReader(objectMapper);
    }

    /**
     * The JSON errors of {@code /api/ingest/**}. Exactly one instance, registered as a bean only (not also through
     * {@code extendHandlerExceptionResolvers}), so one exception is never handled twice.
     */
    @Bean
    public IngestErrorResolver ingestErrorResolver() {
        return new IngestErrorResolver();
    }

    @Bean
    public LocaleChangeInterceptor localeChangeInterceptor() {
        LocaleChangeInterceptor interceptor = new LocaleChangeInterceptor();
        interceptor.setParamName("lang");
        return interceptor;
    }

    /**
     * Serves {@code /manifest.webmanifest} with its registered media type;
     * the embedded server's defaults would send application/octet-stream.
     */
    @Bean
    public WebServerFactoryCustomizer<ConfigurableServletWebServerFactory> webManifestMimeMapping() {
        return factory -> {
            MimeMappings manifest = new MimeMappings();
            manifest.add("webmanifest", "application/manifest+json");
            factory.addMimeMappings(manifest);
        };
    }

    /**
     * One handler per folder (a shared one would look each path up in every folder). These take precedence over
     * Boot's {@code /**} handler, and Boot's ResourceUrlProvider finds them, so {@code @{...}} still rewrites.
     * No Last-Modified check: its 304 is answered before the resolved file's headers are applied, so it would carry
     * no Cache-Control at all. A hashed URL never changes, so a (rare) revalidation simply gets the file again
     * with its long cache.
     */
    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        for (String folder : HASHED_ASSET_FOLDERS) {
            registry.addResourceHandler("/" + folder + "/**")
                    .addResourceLocations("classpath:/static/" + folder + "/")
                    .setUseLastModified(false)
                    .resourceChain(true)
                    .addResolver(new HashedAssetCacheResolver())
                    .addResolver(new VersionResourceResolver().addContentVersionStrategy("/**"));
        }
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(localeChangeInterceptor());
    }

    @Override
    public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
        resolvers.add(new CurrentUserIdArgumentResolver());
    }
}
