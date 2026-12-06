package com.dhuelin.dev.watchguru.streaming.plex;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetAddress;

import static org.assertj.core.api.Assertions.assertThat;

class PlexServerAddressTest {

    @ParameterizedTest
    @ValueSource(strings = {"127.0.0.1", "10.0.0.5", "172.16.3.4", "192.168.1.2", "169.254.169.254",
            "100.64.0.1", "0.0.0.0", "::1", "fd00::1", "fe80::1", "::ffff:127.0.0.1", "::ffff:10.1.2.3",
            "::10.1.2.3", "64:ff9b::a00:1", "2002:a00:1::1", "2002:7f00:1::1"})
    @DisplayName("private, loopback and link-local addresses are never called")
    void refusesPrivateAddresses(String address) throws Exception {
        assertThat(PlexServerAddress.isPublic(InetAddress.getByName(address))).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"8.8.8.8", "203.0.113.7", "2001:4860:4860::8888"})
    void acceptsPublicAddresses(String address) throws Exception {
        assertThat(PlexServerAddress.isPublic(InetAddress.getByName(address))).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://1-2-3-4.abc.plex.direct:32400", "https://example.com",
            "https://internal.watch-guru.test", "https://user@1-2-3-4.abc.plex.direct", "not a uri", ""})
    @DisplayName("only https addresses under plex.direct are considered")
    void refusesOtherAddresses(String uri) {
        assertThat(PlexServerAddress.check(uri, false)).isEmpty();
    }
}
