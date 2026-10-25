package com.misfinanzas.expensetracker.config;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.io.AbstractResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.lang.Nullable;
import org.springframework.util.StringUtils;
import org.springframework.web.servlet.resource.AbstractResourceResolver;
import org.springframework.web.servlet.resource.HttpResource;
import org.springframework.web.servlet.resource.ResourceResolverChain;
import org.springframework.web.servlet.resource.VersionResourceResolver;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URL;
import java.time.Duration;
import java.util.List;
import java.util.Objects;

/**
 * Caches a static file for a year, but only when it was requested by its content-hashed name
 * ({@code /css/app-<md5>.css}): a deploy that changes the file changes that URL, so its bytes never change.
 * Placed before the {@link VersionResourceResolver}, which also serves the plain name ({@code /css/app.css});
 * that URL's bytes do change between deploys, so it gets no Cache-Control here and keeps Spring Security's
 * no-store. Pages only ever reference the hashed names ({@code @{...}} in the templates).
 */
final class HashedAssetCacheResolver extends AbstractResourceResolver {

    static final CacheControl IMMUTABLE = CacheControl.maxAge(Duration.ofDays(365)).cachePublic().immutable();

    @Override
    @Nullable
    protected Resource resolveResourceInternal(@Nullable HttpServletRequest request, String requestPath,
                                               List<? extends Resource> locations, ResourceResolverChain chain) {
        Resource resource = chain.resolveResource(request, requestPath, locations);
        return resource == null || !requestedByHash(requestPath, resource) ? resource : new ImmutableResource(resource);
    }

    /** The version resolver answers a hashed name (app-<md5>.css) with the original file (app.css). */
    private static boolean requestedByHash(String requestPath, Resource resource) {
        return !Objects.equals(StringUtils.getFilename(requestPath), resource.getFilename());
    }

    @Override
    @Nullable
    protected String resolveUrlPathInternal(String resourceUrlPath, List<? extends Resource> locations,
                                            ResourceResolverChain chain) {
        return chain.resolveUrlPath(resourceUrlPath, locations);
    }

    /**
     * The resolved file plus the long Cache-Control. ResourceHttpRequestHandler copies an {@link HttpResource}'s
     * headers onto the response, so Spring Security (which only writes its cache headers when none are set) leaves
     * it alone; a miss or an error page never gets here and keeps no-store.
     */
    private static final class ImmutableResource extends AbstractResource implements HttpResource {

        private final Resource file;

        ImmutableResource(Resource file) {
            this.file = file;
        }

        @Override
        public HttpHeaders getResponseHeaders() {
            HttpHeaders headers = new HttpHeaders();
            if (file instanceof HttpResource http) {
                headers.putAll(http.getResponseHeaders()); // the version resolver's ETag
            }
            headers.setCacheControl(IMMUTABLE);
            return headers;
        }

        @Override
        public InputStream getInputStream() throws IOException {
            return file.getInputStream();
        }

        @Override
        public boolean exists() {
            return file.exists();
        }

        @Override
        public boolean isReadable() {
            return file.isReadable();
        }

        @Override
        public boolean isFile() {
            return file.isFile();
        }

        @Override
        public URL getURL() throws IOException {
            return file.getURL();
        }

        @Override
        public URI getURI() throws IOException {
            return file.getURI();
        }

        @Override
        public File getFile() throws IOException {
            return file.getFile();
        }

        @Override
        public long contentLength() throws IOException {
            return file.contentLength();
        }

        @Override
        public long lastModified() throws IOException {
            return file.lastModified();
        }

        @Override
        public Resource createRelative(String relativePath) throws IOException {
            return file.createRelative(relativePath);
        }

        @Override
        @Nullable
        public String getFilename() {
            return file.getFilename();
        }

        @Override
        public String getDescription() {
            return file.getDescription();
        }
    }
}
