package com.dhuelin.dev.watchguru.streaming.plex;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Locale;
import java.util.Optional;

/**
 * Decides whether a server address plex.tv handed us is one to call.
 *
 * <p>This is the one place this service makes a request to an address a user
 * controls. A Plex server publishes its own connection list, and its owner can
 * add any "custom server access URL" they like -- including one that names this
 * service's own network. Calling it would send a request, with the user's Plex
 * token in a header, wherever they pointed it. So an address is only called
 * when all of these hold:
 *
 * <ul>
 *   <li>it is https, so the token never crosses the network in clear;</li>
 *   <li>its host is under {@code plex.direct}, the domain Plex issues
 *       certificates for and whose names encode the address they resolve to;
 *       </li>
 *   <li>every address it resolves to is a public one. A plex.direct name can
 *       encode {@code 127.0.0.1} as easily as anything else, and those are the
 *       names a server's LAN connections use.</li>
 * </ul>
 *
 * <p>Redirects are not followed either (see {@code PlexClientConfig}), or a
 * public address could hand the request on to a private one.
 */
final class PlexServerAddress {

    private static final String PLEX_DIRECT = ".plex.direct";

    private PlexServerAddress() {
    }

    /** @return the address to call, or empty when it must not be called */
    static Optional<URI> check(String uri, boolean allowPrivateAddresses) {
        if (uri == null || uri.isBlank()) {
            return Optional.empty();
        }
        URI parsed;
        try {
            parsed = URI.create(uri.trim());
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
        String host = parsed.getHost();
        if (!"https".equalsIgnoreCase(parsed.getScheme()) || host == null
                || parsed.getUserInfo() != null) {
            return Optional.empty();
        }
        if (allowPrivateAddresses) {
            return Optional.of(parsed);
        }
        if (!host.toLowerCase(Locale.ROOT).endsWith(PLEX_DIRECT)) {
            return Optional.empty();
        }
        try {
            InetAddress[] addresses = InetAddress.getAllByName(host);
            for (InetAddress address : addresses) {
                if (!isPublic(address)) {
                    return Optional.empty();
                }
            }
            return addresses.length == 0 ? Optional.empty() : Optional.of(parsed);
        } catch (UnknownHostException e) {
            return Optional.empty();
        }
    }

    static boolean isPublic(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                || address.isSiteLocalAddress() || address.isMulticastAddress()) {
            return false;
        }
        byte[] bytes = address.getAddress();
        if (address instanceof Inet4Address) {
            int first = bytes[0] & 0xff;
            int second = bytes[1] & 0xff;
            // 100.64.0.0/10 carrier-grade NAT, 0.0.0.0/8, 192.0.0.0/24,
            // 198.18.0.0/15 benchmarking, 240.0.0.0/4 reserved.
            return !(first == 0
                    || (first == 100 && second >= 64 && second <= 127)
                    || (first == 192 && second == 0 && (bytes[2] & 0xff) == 0)
                    || (first == 198 && (second == 18 || second == 19))
                    || first >= 240);
        }
        if (address instanceof Inet6Address) {
            int first = bytes[0] & 0xff;
            // fc00::/7 unique local; fec0::/10 is caught by isSiteLocalAddress.
            if ((first & 0xfe) == 0xfc) {
                return false;
            }
            // An IPv4-mapped address is as private as the address it maps.
            boolean mapped = true;
            for (int i = 0; i < 10; i++) {
                mapped &= bytes[i] == 0;
            }
            if (mapped && (bytes[10] & 0xff) == 0xff && (bytes[11] & 0xff) == 0xff) {
                try {
                    return isPublic(InetAddress.getByAddress(
                            new byte[]{bytes[12], bytes[13], bytes[14], bytes[15]}));
                } catch (UnknownHostException e) {
                    return false;
                }
            }
        }
        return true;
    }
}
