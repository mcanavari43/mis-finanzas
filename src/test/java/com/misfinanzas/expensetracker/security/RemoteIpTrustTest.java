package com.misfinanzas.expensetracker.security;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The per-IP login throttle keys on request.getRemoteAddr(), which Tomcat's
 * RemoteIpValve rewrites from X-Forwarded-For. That is only safe when the
 * header is honoured solely for connections from the reverse proxy: loopback
 * and the Docker bridge range, nothing else (not the whole RFC 1918 space,
 * which is Tomcat's default).
 */
@SpringBootTest
class RemoteIpTrustTest {

    @Value("${server.tomcat.remoteip.internal-proxies}")
    private String internalProxies;

    private boolean trusted(String address) {
        return Pattern.matches(internalProxies, address);
    }

    @Test
    void theProxyAddressesAreTrusted() {
        assertThat(trusted("127.0.0.1")).isTrue();
        assertThat(trusted("0:0:0:0:0:0:0:1")).isTrue();
        assertThat(trusted("::1")).isTrue();
        assertThat(trusted("172.17.0.1")).isTrue();   // docker0 gateway
        assertThat(trusted("172.31.255.254")).isTrue();
    }

    @Test
    void everyOtherAddressIsUntrustedSoASpoofedForwardedForIsIgnored() {
        assertThat(trusted("203.0.113.9")).isFalse();  // public
        assertThat(trusted("10.1.2.3")).isFalse();     // other private ranges are not the proxy
        assertThat(trusted("192.168.1.5")).isFalse();
        assertThat(trusted("172.32.0.1")).isFalse();
        assertThat(trusted("172.15.0.1")).isFalse();
        assertThat(trusted("100.64.0.1")).isFalse();
    }
}
