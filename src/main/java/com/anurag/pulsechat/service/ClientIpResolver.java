package com.anurag.pulsechat.service;

import org.springframework.http.HttpHeaders;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.stereotype.Component;

import java.net.InetSocketAddress;

/**
 * Resolves visitor IP address, TLS/WSS scheme, and Cloudflare edge metadata
 * from incoming HTTP/WebSocket upgrade headers without trusting empty values.
 */
@Component
public class ClientIpResolver {

    public record EdgeMetadata(
            String remoteAddress,
            String protocol,
            boolean cloudflareProxied,
            String cfRay
    ) {
    }

    public EdgeMetadata resolve(ServerHttpRequest request) {
        HttpHeaders headers = request.getHeaders();

        String cfConnectingIp = firstNonBlank(headers.getFirst("CF-Connecting-IP"));
        String xForwardedFor = firstNonBlank(headers.getFirst("X-Forwarded-For"));
        String cfRay = firstNonBlank(headers.getFirst("CF-Ray"));
        String cfVisitor = firstNonBlank(headers.getFirst("CF-Visitor"));
        String xForwardedProto = firstNonBlank(headers.getFirst("X-Forwarded-Proto"));

        String ip;
        if (cfConnectingIp != null) {
            ip = cfConnectingIp;
        } else if (xForwardedFor != null) {
            int comma = xForwardedFor.indexOf(',');
            ip = (comma > 0 ? xForwardedFor.substring(0, comma) : xForwardedFor).trim();
        } else {
            InetSocketAddress remote = request.getRemoteAddress();
            ip = (remote != null && remote.getAddress() != null)
                    ? remote.getAddress().getHostAddress()
                    : "unknown";
        }

        boolean tls = false;
        if (xForwardedProto != null) {
            tls = "https".equalsIgnoreCase(xForwardedProto) || "wss".equalsIgnoreCase(xForwardedProto);
        } else if (cfVisitor != null) {
            tls = cfVisitor.toLowerCase().contains("\"https\"");
        } else if (request.getURI() != null && request.getURI().getScheme() != null) {
            String scheme = request.getURI().getScheme();
            tls = "https".equalsIgnoreCase(scheme) || "wss".equalsIgnoreCase(scheme);
        }

        boolean cfProxied = cfRay != null || cfConnectingIp != null || cfVisitor != null;
        return new EdgeMetadata(ip, tls ? "WSS" : "WS", cfProxied, cfRay);
    }

    private String firstNonBlank(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
