package com.dhuelin.dev.watchguru.security;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import static org.assertj.core.api.Assertions.assertThat;

/** Who is asking, for a caller without a token (#404). */
class ClientAddressTest {

    @AfterEach
    void tearDown() {
        RequestContextHolder.resetRequestAttributes();
    }

    private static MockHttpServletRequest request(String remote, String header, String value) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr(remote);
        if (header != null) {
            request.addHeader(header, value);
        }
        return request;
    }

    @Test
    @DisplayName("the proxy's header names the client where one is configured, the connection otherwise")
    void headerOrConnection() {
        ClientAddress behindProxy = new ClientAddress("Fly-Client-IP");
        ClientAddress direct = new ClientAddress("");

        assertThat(behindProxy.of(request("10.0.0.1", "Fly-Client-IP", "203.0.113.7"))).isEqualTo("ip:203.0.113.7");
        assertThat(behindProxy.of(request("10.0.0.1", null, null))).isEqualTo("ip:10.0.0.1");
        // Not an address: nothing a caller sends there is believed, or looked up.
        assertThat(behindProxy.of(request("10.0.0.1", "Fly-Client-IP", "example.test"))).isEqualTo("ip:10.0.0.1");
        // Without a configured header, one that a caller sends counts for nothing.
        assertThat(direct.of(request("10.0.0.1", "Fly-Client-IP", "203.0.113.7"))).isEqualTo("ip:10.0.0.1");
    }

    @Test
    @DisplayName("an IPv6 client is told apart by its /64, as the request budgets do")
    void ipv6() {
        ClientAddress behindProxy = new ClientAddress("Fly-Client-IP");

        assertThat(behindProxy.of(request("10.0.0.1", "Fly-Client-IP", "2001:db8:1:2:aaaa:bbbb:cccc:dddd")))
                .isEqualTo(behindProxy.of(request("10.0.0.1", "Fly-Client-IP", "2001:db8:1:2::1")))
                .isNotEqualTo(behindProxy.of(request("10.0.0.1", "Fly-Client-IP", "2001:db8:1:3::1")));

        // The same without a proxy, by the connection's own address (#507).
        ClientAddress direct = new ClientAddress("");
        assertThat(direct.of(request("2001:db8:1:2:aaaa:bbbb:cccc:dddd", null, null)))
                .isEqualTo(direct.of(request("2001:db8:1:2::1", null, null)))
                .isNotEqualTo(direct.of(request("2001:db8:1:3::1", null, null)));
    }

    @Test
    @DisplayName("outside a request there is nobody asking")
    void currentRequest() {
        ClientAddress direct = new ClientAddress("");
        assertThat(direct.ofCurrentRequest()).isEmpty();

        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request("192.0.2.9", null, null)));
        assertThat(direct.ofCurrentRequest()).contains("ip:192.0.2.9");
    }
}
