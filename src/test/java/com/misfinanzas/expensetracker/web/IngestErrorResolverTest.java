package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.security.IngestJsonErrors;
import com.misfinanzas.expensetracker.security.IngestPayloadTooLargeException;
import com.misfinanzas.expensetracker.service.AmountRejectedException;
import com.misfinanzas.expensetracker.service.IngestTokenRevokedException;
import org.junit.jupiter.api.Test;
import org.springframework.core.Ordered;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class IngestErrorResolverTest {

    private final IngestErrorResolver resolver = new IngestErrorResolver();

    /** The response when the resolver handled the exception, null when it stepped aside. */
    private MockHttpServletResponse resolve(String path, String contextPath, Exception exception) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", contextPath + path);
        request.setContextPath(contextPath);
        MockHttpServletResponse response = new MockHttpServletResponse();
        ModelAndView result = resolver.resolveException(request, response, null, exception);
        return result == null ? null : response;
    }

    private void expect(Exception exception, int status, String code) throws Exception {
        MockHttpServletResponse response = resolve("/api/ingest/expenses", "", exception);

        assertThat(response).as(exception.getClass().getSimpleName()).isNotNull();
        assertThat(response.getStatus()).as(exception.getClass().getSimpleName()).isEqualTo(status);
        assertThat(response.getContentType()).startsWith("application/json");
        assertThat(response.getContentAsString()).startsWith("{\"error\":\"" + code + "\",\"message\":\"");
        assertThat(response.getForwardedUrl()).isNull();
    }

    @Test
    void mapsEachFailureToItsStatusAndCode() throws Exception {
        expect(new NoResourceFoundException(HttpMethod.POST, "api/ingest/nope"), 404, "not_found");
        expect(new HttpRequestMethodNotSupportedException("GET"), 405, "method_not_allowed");
        expect(new HttpMediaTypeNotSupportedException(MediaType.TEXT_PLAIN, List.of(MediaType.APPLICATION_JSON)),
                415, "unsupported_media_type");
        expect(new MalformedIngestRequestException("amount is required"), 400, "malformed_request");
        expect(new IngestPayloadTooLargeException(), 413, "payload_too_large");
        expect(new AmountRejectedException(AmountRejectedException.AMBIGUOUS_AMOUNT, "ambiguous"), 422,
                "ambiguous_amount");
        expect(new AmountRejectedException(AmountRejectedException.INVALID_CURRENCY, "bad"), 422, "invalid_currency");
        expect(new IngestTokenRevokedException(), 401, "unauthorized");
        expect(new DataIntegrityViolationException("second"), 500, "internal_error");
        expect(new IllegalStateException("boom"), 500, "internal_error");
    }

    @Test
    void aRevokedTokenIsTheSame401AsEveryOtherOne() throws Exception {
        MockHttpServletResponse expected = new MockHttpServletResponse();
        IngestJsonErrors.unauthorized(new MockHttpServletRequest(), expected, null);

        MockHttpServletResponse response = resolve("/api/ingest/expenses", "", new IngestTokenRevokedException());

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getHeader("WWW-Authenticate")).isEqualTo("Bearer");
        assertThat(response.getContentType()).isEqualTo(expected.getContentType());
        assertThat(response.getContentAsString()).isEqualTo(expected.getContentAsString());
    }

    @Test
    void anOversizedBodyIsFoundInTheCauseChain() throws Exception {
        expect(new RuntimeException("wrapper", new IngestPayloadTooLargeException()), 413, "payload_too_large");
    }

    @Test
    void anInternalErrorNeverShowsItsMessageOrAStackTrace() throws Exception {
        MockHttpServletResponse response = resolve("/api/ingest/expenses", "",
                new IllegalStateException("secret detail"));

        assertThat(response.getContentAsString()).doesNotContain("secret detail").doesNotContain("at com.");
    }

    @Test
    void handlesTheBarePathAndHonoursTheContextPath() {
        assertThat(resolve("/api/ingest", "", new IllegalStateException())).isNotNull();
        assertThat(resolve("/api/ingest/x", "/app", new IllegalStateException())).isNotNull();
    }

    @Test
    void staysOutOfEveryOtherPath() {
        assertThat(resolve("/api/ingestx", "", new IllegalStateException())).isNull();
        assertThat(resolve("/dashboard", "", new IllegalStateException())).isNull();
        assertThat(resolve("/app/api/ingest/x", "", new IllegalStateException())).isNull();
        assertThat(resolve("/API/INGEST/x", "", new IllegalStateException())).isNull();
    }

    @Test
    void runsBeforeEveryOtherResolver() {
        assertThat(resolver.getOrder()).isEqualTo(Ordered.HIGHEST_PRECEDENCE);
    }
}
