package com.misfinanzas.expensetracker.security;

import com.misfinanzas.expensetracker.service.IngestIdentity;
import com.misfinanzas.expensetracker.service.IngestTokenService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;

import java.io.IOException;
import java.time.Clock;
import java.time.ZoneId;
import java.util.Locale;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class IngestBearerAuthenticationFilterTest {

    private static final String TOKEN = "A".repeat(43);
    private static final String UNKNOWN = "B".repeat(43);
    private static final IngestIdentity IDENTITY = new IngestIdentity(5, 9, Locale.forLanguageTag("es"),
            ZoneId.of("Europe/Rome"));

    private final IngestTokenService tokens = mock(IngestTokenService.class);
    private final IngestThrottle throttle = new IngestThrottle(Clock.systemUTC());
    private final IngestBearerAuthenticationFilter filter = new IngestBearerAuthenticationFilter(tokens, throttle);
    private final FilterChain chain = mock(FilterChain.class);

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    private static MockHttpServletRequest request(String authorization, String address) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/ingest/expenses");
        request.setRemoteAddr(address);
        if (authorization != null) {
            request.addHeader("Authorization", authorization);
        }
        return request;
    }

    private MockHttpServletResponse run(MockHttpServletRequest request) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, chain);
        return response;
    }

    @Test
    void everyKindOfFailureIsTheSameByteIdentical401() throws Exception {
        when(tokens.identify(UNKNOWN)).thenReturn(Optional.empty()); // unknown, revoked or disabled owner
        String[] headers = {null, "Bearer", "Basic abc", "Bearer short", "Bearer " + TOKEN + "x", "Bearer " + UNKNOWN};

        for (String header : headers) {
            MockHttpServletResponse response = run(request(header, "10.0.0.1"));

            assertThat(response.getStatus()).as(String.valueOf(header)).isEqualTo(401);
            assertThat(response.getContentType()).startsWith("application/json");
            assertThat(response.getContentAsString())
                    .isEqualTo("{\"error\":\"unauthorized\",\"message\":\"Missing or invalid token\"}");
        }
        verify(chain, never()).doFilter(any(), any());
    }

    @Test
    void anOversizedHeaderIsRefusedBeforeAnyHashing() throws Exception {
        MockHttpServletResponse response = run(request("Bearer " + "A".repeat(10_000), "10.0.0.1"));

        assertThat(response.getStatus()).isEqualTo(401);
        verify(tokens, never()).identify(anyString());
    }

    @Test
    void aTokenInTheQueryTheBodyOrACookieIsIgnored() throws Exception {
        MockHttpServletRequest request = request(null, "10.0.0.1");
        request.setParameter("token", TOKEN);
        request.setCookies(new Cookie("token", TOKEN));
        request.setContent(("{\"token\":\"" + TOKEN + "\"}").getBytes());

        assertThat(run(request).getStatus()).isEqualTo(401);
        verify(tokens, never()).identify(anyString());
    }

    @Test
    void theTwentyFirstFailureFromAnAddressIs429() throws Exception {
        for (int i = 0; i < 20; i++) {
            assertThat(run(request(null, "10.0.0.1")).getStatus()).isEqualTo(401);
        }

        MockHttpServletResponse blocked = run(request(null, "10.0.0.1"));

        assertThat(blocked.getStatus()).isEqualTo(429);
        assertThat(blocked.getHeader("Retry-After")).isEqualTo("900");
        assertThat(blocked.getContentAsString()).contains("\"error\":\"rate_limited\"");
    }

    @Test
    void theTwentyFirstFailureFromAnAddressIs429ButAValidTokenFromItStillPasses() throws Exception {
        when(tokens.identify(TOKEN)).thenReturn(Optional.of(IDENTITY));
        for (int i = 0; i < 20; i++) {
            assertThat(run(request(null, "10.0.0.1")).getStatus()).isEqualTo(401);
        }

        MockHttpServletResponse blocked = run(request("Bearer " + UNKNOWN, "10.0.0.1"));
        MockHttpServletResponse valid = run(request("Bearer " + TOKEN, "10.0.0.1"));

        assertThat(blocked.getStatus()).isEqualTo(429);
        assertThat(blocked.getHeader("Retry-After")).isEqualTo("900");
        assertThat(blocked.getContentAsString()).contains("\"error\":\"rate_limited\"");
        assertThat(valid.getStatus()).isEqualTo(200);
        verify(tokens).markUsed(IDENTITY);
    }

    @Test
    void aBlockedAddressDoesNotRecordFurtherFailuresSoItsBlockDoesNotExtend() throws Exception {
        IngestThrottle spied = org.mockito.Mockito.spy(throttle);
        IngestBearerAuthenticationFilter spiedFilter = new IngestBearerAuthenticationFilter(tokens, spied);
        for (int i = 0; i < 20; i++) {
            spiedFilter.doFilter(request(null, "10.0.0.1"), new MockHttpServletResponse(), chain);
        }
        org.mockito.Mockito.clearInvocations(spied);

        for (int i = 0; i < 3; i++) {
            MockHttpServletResponse response = new MockHttpServletResponse();
            spiedFilter.doFilter(request("Bearer " + UNKNOWN, "10.0.0.1"), response, chain);
            assertThat(response.getStatus()).isEqualTo(429);
        }

        verify(spied, never()).allowFailure(anyString());
    }

    @Test
    void aSuccessfulAuthenticationSetsTheIdentityAndContinues() throws Exception {
        when(tokens.identify(TOKEN)).thenReturn(Optional.of(IDENTITY));
        doAnswer(invocation -> {
            var authentication = SecurityContextHolder.getContext().getAuthentication();
            assertThat(authentication).isInstanceOf(IngestAuthentication.class);
            assertThat(((IngestAuthentication) authentication).identity()).isEqualTo(IDENTITY);
            assertThat(authentication.isAuthenticated()).isTrue();
            return null;
        }).when(chain).doFilter(any(), any());

        MockHttpServletResponse response = run(request("Bearer " + TOKEN, "10.0.0.1"));

        assertThat(response.getStatus()).isEqualTo(200);
        verify(chain).doFilter(any(HttpServletRequest.class), any());
    }

    @Test
    void theSecurityContextIsEmptyOnceTheFilterReturns() throws Exception {
        when(tokens.identify(TOKEN)).thenReturn(Optional.of(IDENTITY));
        SecurityContextHolder.clearContext();

        run(request("Bearer " + TOKEN, "10.0.0.1"));

        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @Test
    void theSecurityContextIsEmptyEvenWhenTheChainFails() throws Exception {
        when(tokens.identify(TOKEN)).thenReturn(Optional.of(IDENTITY));
        doThrow(new IllegalStateException("boom")).when(chain).doFilter(any(), any());
        SecurityContextHolder.clearContext();

        MockHttpServletResponse response = run(request("Bearer " + TOKEN, "10.0.0.1"));

        assertThat(response.getStatus()).isEqualTo(500);
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @Test
    void aPathOutsideIngestPassesThroughUntouched() throws Exception {
        for (String path : new String[]{"/dashboard", "/api/ingestx", "/api/other/ingest", "/API/INGEST/x"}) {
            MockHttpServletRequest request = new MockHttpServletRequest("POST", path);
            request.setRemoteAddr("10.0.0.1");
            MockHttpServletResponse response = new MockHttpServletResponse();

            filter.doFilter(request, response, chain);

            assertThat(response.getStatus()).as(path).isEqualTo(200);
        }
        verify(chain, times(4)).doFilter(any(), any());
        verify(tokens, never()).identify(anyString());
        assertThat(throttle.isFailureBlocked("10.0.0.1")).isFalse();
    }

    @Test
    void theBarePathAndThePathUnderAContextPathAreFiltered() throws Exception {
        MockHttpServletRequest bare = new MockHttpServletRequest("POST", "/api/ingest");
        bare.setRemoteAddr("10.0.0.1");
        MockHttpServletRequest inContext = new MockHttpServletRequest("POST", "/app/api/ingest/expenses");
        inContext.setContextPath("/app");
        inContext.setRemoteAddr("10.0.0.1");

        assertThat(run(bare).getStatus()).isEqualTo(401);
        assertThat(run(inContext).getStatus()).isEqualTo(401);
        verify(chain, never()).doFilter(any(), any());
    }

    @Test
    void aTooLargeBodyThatSurfacesFromTheChainIs413() throws Exception {
        when(tokens.identify(TOKEN)).thenReturn(Optional.of(IDENTITY));
        doThrow(new IngestPayloadTooLargeException()).when(chain).doFilter(any(), any());

        MockHttpServletResponse response = run(request("Bearer " + TOKEN, "10.0.0.1"));

        assertThat(response.getStatus()).isEqualTo(413);
        assertThat(response.getContentAsString()).contains("\"error\":\"payload_too_large\"");
    }

    @Test
    void aTooLargeBodyWrappedAsACauseIs413() throws Exception {
        when(tokens.identify(TOKEN)).thenReturn(Optional.of(IDENTITY));
        doThrow(new ServletException("read failed", new IOException(new IngestPayloadTooLargeException())))
                .when(chain).doFilter(any(), any());

        MockHttpServletResponse response = run(request("Bearer " + TOKEN, "10.0.0.1"));

        assertThat(response.getStatus()).isEqualTo(413);
        assertThat(response.getContentAsString()).contains("\"error\":\"payload_too_large\"");
    }

    @Test
    void theSixtyFirstRequestOfATokenIs429WithRetryAfter() throws Exception {
        when(tokens.identify(TOKEN)).thenReturn(Optional.of(IDENTITY));
        for (int i = 0; i < 60; i++) {
            assertThat(run(request("Bearer " + TOKEN, "10.0.0.1")).getStatus()).isEqualTo(200);
        }

        MockHttpServletResponse response = run(request("Bearer " + TOKEN, "10.0.0.1"));

        assertThat(response.getStatus()).isEqualTo(429);
        assertThat(response.getHeader("Retry-After")).isEqualTo("3600");
    }

    @Test
    void aTokenOverItsLimitIs429WithoutBeingStampedAsUsed() throws Exception {
        when(tokens.identify(TOKEN)).thenReturn(Optional.of(IDENTITY));
        for (int i = 0; i < 60; i++) {
            run(request("Bearer " + TOKEN, "10.0.0.1"));
        }
        verify(tokens, times(60)).markUsed(IDENTITY);

        MockHttpServletResponse response = run(request("Bearer " + TOKEN, "10.0.0.1"));

        assertThat(response.getStatus()).isEqualTo(429);
        verify(tokens, times(60)).markUsed(IDENTITY); // the 61st did not write
        verify(tokens, never()).authenticate(anyString());
    }

    @Test
    void aBodyOverSixteenKilobytesIs413WithoutReachingTheController() throws Exception {
        when(tokens.identify(TOKEN)).thenReturn(Optional.of(IDENTITY));
        MockHttpServletRequest request = request("Bearer " + TOKEN, "10.0.0.1");
        request.setContent(new byte[16 * 1024 + 1]);

        MockHttpServletResponse response = run(request);

        assertThat(response.getStatus()).isEqualTo(413);
        assertThat(response.getContentAsString()).contains("\"error\":\"payload_too_large\"");
        verify(chain, never()).doFilter(any(), any());
    }

    @Test
    void anUnexpectedFailureIsAJson500ThatNeverEchoesTheToken() throws Exception {
        when(tokens.identify(TOKEN)).thenThrow(new IllegalStateException("db down for " + TOKEN));

        MockHttpServletResponse response = run(request("Bearer " + TOKEN, "10.0.0.1"));

        assertThat(response.getStatus()).isEqualTo(500);
        assertThat(response.getContentAsString())
                .isEqualTo("{\"error\":\"internal_error\",\"message\":\"Unexpected error\"}")
                .doesNotContain(TOKEN);
    }
}
