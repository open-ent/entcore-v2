package org.entcore.common.http;

import io.vertx.core.MultiMap;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.net.SocketAddress;
import org.junit.Test;

import java.lang.reflect.Proxy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class ClientIpTest {

    private static HttpServerRequest request(final String remote, final String... forwardedFor) {
        final MultiMap headers = MultiMap.caseInsensitiveMultiMap();
        for (String value : forwardedFor) {
            headers.add("X-Forwarded-For", value);
        }
        return (HttpServerRequest) Proxy.newProxyInstance(ClientIpTest.class.getClassLoader(),
                new Class<?>[] { HttpServerRequest.class }, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "headers": return headers;
                        case "remoteAddress": return remote == null ? null : SocketAddress.inetSocketAddress(8009, remote);
                        default: throw new UnsupportedOperationException(method.getName());
                    }
                });
    }

    @Test
    public void adresseAjouteeParLeMandataire() {
        assertEquals("203.0.113.7", ClientIp.of(request("10.42.0.5", "203.0.113.7")));
    }

    @Test
    public void enTeteFalsifieSansEffet() {
        assertEquals("203.0.113.7", ClientIp.of(request("10.42.0.5", "198.51.100.1, 203.0.113.7")));
        assertEquals("203.0.113.7", ClientIp.of(request("10.42.0.5", "198.51.100.1,192.0.2.9 ,  203.0.113.7")));
    }

    @Test
    public void enTeteRepeteSansEffet() {
        assertEquals("203.0.113.7", ClientIp.of(request("10.42.0.5", "198.51.100.1", "203.0.113.7")));
    }

    @Test
    public void ipv6EtPort() {
        assertEquals("2001:db8::1", ClientIp.of(request("10.42.0.5", "198.51.100.1, 2001:db8::1")));
        assertEquals("2001:db8::1", ClientIp.of(request("10.42.0.5", "[2001:db8::1]:443")));
        assertEquals("203.0.113.7", ClientIp.of(request("10.42.0.5", "203.0.113.7:51000")));
    }

    @Test
    public void sansMandataire() {
        assertEquals("127.0.0.1", ClientIp.of(request("127.0.0.1")));
        assertEquals("127.0.0.1", ClientIp.of(request("127.0.0.1", "")));
        assertEquals("127.0.0.1", ClientIp.of(request("127.0.0.1", "198.51.100.1, ")));
    }

    @Test
    public void indeterminable() {
        assertNull(ClientIp.of(null));
        assertNull(ClientIp.of(request(null)));
        assertNull(ClientIp.lastHop(null));
    }
}
