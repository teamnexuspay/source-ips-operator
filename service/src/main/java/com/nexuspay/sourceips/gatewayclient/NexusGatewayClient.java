package com.nexuspay.sourceips.gatewayclient;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * Calls the NexusPay source gateway. Mutual TLS when {@code nexuspay.gateway.ssl-bundle} names a bundle: the gateway
 * identifies this operator by its client certificate.
 *
 * <p>The spec also asks for an OAuth2 token bound to the certificate and RFC 9421 signatures. The NexusPay gateway does
 * not check either yet; when it does, add them in {@link #send}.
 */
@Component
public class NexusGatewayClient {

    /** Header that marks a PoC test message (see the PoC guide); passed on unchanged. */
    public static final String TEST_MODE = "X-Test-Mode";

    /** What the gateway answered. Header names are lower case. */
    public record Response(int status, byte[] body, Map<String, String> headers) {
        public boolean ok() { return status / 100 == 2; }
        public Optional<String> header(String name) { return Optional.ofNullable(headers.get(name.toLowerCase())); }
    }

    /** The gateway could not be reached or did not answer in time. */
    public static class UnavailableException extends RuntimeException {
        public UnavailableException(String message, Throwable cause) { super(message, cause); }
    }

    private static final String[] PASSED_BACK = {"content-type", "etag", "cache-control", "retry-after"};

    private final HttpClient http;
    private final String base;
    private final Duration timeout;
    private final boolean mockDownstream;

    public NexusGatewayClient(NexusPayProperties properties, ObjectProvider<SslBundles> sslBundles,
                              @Value("${source-ips.mock-downstream:false}") boolean mockDownstream) {
        NexusPayProperties.Gateway gateway = properties.gateway();
        HttpClient.Builder builder = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(gateway.timeout());
        if (StringUtils.hasText(gateway.sslBundle())) {
            builder.sslContext(sslBundles.getObject().getBundle(gateway.sslBundle()).createSslContext());
        }
        this.http = builder.build();
        this.base = gateway.baseUrl().toString().replaceAll("/+$", "");
        this.timeout = gateway.timeout();
        this.mockDownstream = mockDownstream;
    }

    /** A payment setup call; {@code pathAndQuery} is the same as NexusPay's, e.g. {@code /v1/quotes?...}. */
    public Response get(String pathAndQuery, Map<String, String> headers) {
        URI target = uri(pathAndQuery);
        if (mockDownstream) {
            return mockResponse(200, "{\"mock\":true,\"path\":\"" + pathAndQuery + "\"}");
        }
        HttpRequest.Builder request = HttpRequest.newBuilder(target).timeout(timeout).GET()
                .header("Accept", "application/json");
        headers.forEach((k, v) -> { if (v != null) request.header(k, v); });
        return send(request.build());
    }

    /** An ISO 20022 message, e.g. {@code post("/v1/iso20022/pacs008", xml, false)}. */
    public Response post(String path, byte[] xml, boolean testMode) {
        URI target = uri(path);
        if (mockDownstream) {
            return mockResponse(202, "{\"status\":\"ACCEPTED_FOR_PROCESSING\",\"mock\":true}");
        }
        HttpRequest.Builder request = HttpRequest.newBuilder(target).timeout(timeout)
                .header("Content-Type", "application/xml")
                .POST(HttpRequest.BodyPublishers.ofByteArray(xml));
        if (testMode) {
            request.header(TEST_MODE, "true");
        }
        return send(request.build());
    }

    private static Response mockResponse(int status, String body) {
        return new Response(status, body.getBytes(StandardCharsets.UTF_8),
                Map.of("content-type", "application/json", "cache-control", "no-store"));
    }

    /**
     * Only NexusPay API paths under /v1, with plain path segments and a plain query: a PSP's relayed path can never
     * leave the gateway's API (no "..", no encoded slashes, no other host).
     */
    private static final Pattern SAFE_PATH = Pattern.compile(
            "/v1(/[A-Za-z0-9_-][A-Za-z0-9._-]*)+(\\?[A-Za-z0-9._~%&=+-]*)?");

    private URI uri(String pathAndQuery) {
        if (!SAFE_PATH.matcher(pathAndQuery).matches() || pathAndQuery.contains("..") || pathAndQuery.contains("%2")) {
            throw new IllegalArgumentException("not a NexusPay API path: " + pathAndQuery);
        }
        return URI.create(base + pathAndQuery);
    }

    private Response send(HttpRequest request) {
        try {
            HttpResponse<byte[]> r = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
            Map<String, String> headers = new java.util.HashMap<>();
            for (String name : PASSED_BACK) {
                r.headers().firstValue(name).ifPresent(v -> headers.put(name, v));
            }
            return new Response(r.statusCode(), r.body(), headers);
        } catch (IOException e) {
            throw new UnavailableException("NexusPay gateway unreachable: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new UnavailableException("interrupted", e);
        }
    }
}
