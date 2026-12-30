package com.anurag.pulsechat;

import com.anurag.pulsechat.service.ClientIpResolver;
import org.junit.jupiter.api.Test;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.assertj.core.api.Assertions.assertThat;

class ClientIpResolverTest {

    private final ClientIpResolver resolver = new ClientIpResolver();

    @Test
    void extractsCloudflareEdgeHeadersAndWssScheme() {
        MockHttpServletRequest servletReq = new MockHttpServletRequest("GET", "/ws");
        servletReq.addHeader("CF-Connecting-IP", "203.0.113.42");
        servletReq.addHeader("CF-Ray", "91ab23cd-CCU");
        servletReq.addHeader("CF-Visitor", "{\"scheme\":\"https\"}");
        servletReq.addHeader("X-Forwarded-Proto", "https");

        ClientIpResolver.EdgeMetadata meta = resolver.resolve(new ServletServerHttpRequest(servletReq));
        assertThat(meta.remoteAddress()).isEqualTo("203.0.113.42");
        assertThat(meta.protocol()).isEqualTo("WSS");
        assertThat(meta.cloudflareProxied()).isTrue();
        assertThat(meta.cfRay()).isEqualTo("91ab23cd-CCU");
    }

    @Test
    void fallsBackToForwardedForThenRemoteAddressLocally() {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/ws");
        req.setRemoteAddr("127.0.0.1");
        req.addHeader("X-Forwarded-For", "198.51.100.7, 10.0.0.1");

        ClientIpResolver.EdgeMetadata meta = resolver.resolve(new ServletServerHttpRequest(req));
        assertThat(meta.remoteAddress()).isEqualTo("198.51.100.7");
        assertThat(meta.protocol()).isEqualTo("WS");
        assertThat(meta.cloudflareProxied()).isFalse();
    }
}
