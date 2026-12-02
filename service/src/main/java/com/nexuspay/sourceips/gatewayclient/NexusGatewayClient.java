package com.nexuspay.sourceips.gatewayclient;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * Calls the NexusPay source gateway. Retries 429 (honouring Retry-After), 502, 503, 504 and no answer, with exponential
 * backoff; every call is safe to repeat (messages are deduplicated by Message ID, service requests by Idempotency-Key).
 *
 * <p>Prototype security: plain HTTP by default; mutual TLS when {@code nexuspay.gateway.ssl-bundle} names a bundle.
 * The spec's OAuth2 token and RFC 9421 signatures (11.7.1) are left out of the prototype.
 */
@Component
public class NexusGatewayClient {

    private static final Logger log = LoggerFactory.getLogger(NexusGatewayClient.class);

    /** Marks a demo request (a demo session upstream): settled in the DEMO book and passed on unchanged. No header: live. */
    public static final String DEMO_MODE = "X-Demo-Mode";
    public static final String TEST_MODE = RequestMode.TEST_MODE;

    /** What the gateway answered. Header names are lower case. */
    public record Response(int status, byte[] body, Map<String, String> headers) {
        public boolean ok() { return status / 100 == 2; }
        public Optional<String> header(String name) { return Optional.ofNullable(headers.get(name.toLowerCase())); }
        public String text() { return new String(body, StandardCharsets.UTF_8); }
    }

    /** The gateway could not be reached or did not answer in time. */
    public static class UnavailableException extends RuntimeException {
        public UnavailableException(String message, Throwable cause) { super(message, cause); }
    }

    /**
     * Only NexusPay API paths under /v1, with plain path segments and a plain query: a relayed path can never leave the
     * gateway's API (no "..", no encoded slashes or dots, no other host).
     */
    private static final Pattern SAFE_PATH = Pattern.compile("/v1(/[A-Za-z0-9_-][A-Za-z0-9._-]*)+(\\?[A-Za-z0-9._~%&=+-]*)?");
    private static final String[] PASSED_BACK = {"content-type", "etag", "cache-control", "retry-after"};

    private final HttpClient http;
    private final String base;
    private final NexusPayProperties.Gateway gateway;
    private final boolean mockDownstream;

    @Autowired
    public NexusGatewayClient(NexusPayProperties properties, ObjectProvider<SslBundles> sslBundles,
                              @Value("${source-ips.mock-downstream:false}") boolean mockDownstream) {
        this(properties, sslBundles::getObject, mockDownstream);
    }

    public NexusGatewayClient(NexusPayProperties properties, Supplier<SslBundles> sslBundles) {
        this(properties, sslBundles, false);
    }

    private NexusGatewayClient(NexusPayProperties properties, Supplier<SslBundles> sslBundles, boolean mockDownstream) {
        this.gateway = properties.gateway();
        HttpClient.Builder builder = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(gateway.timeout());
        if (StringUtils.hasText(gateway.sslBundle())) {
            builder.sslContext(sslBundles.get().getBundle(gateway.sslBundle()).createSslContext());
        }
        this.http = builder.build();
        this.base = gateway.baseUrl().toString().replaceAll("/+$", "");
        this.mockDownstream = mockDownstream;
    }

    /** A GET: payment setup, operations and report downloads. {@code pathAndQuery} is NexusPay's, e.g. {@code /v1/quotes?...}. */
    public Response get(String pathAndQuery, Map<String, String> headers) {
        Map<String, String> h = new HashMap<>(headers);
        h.putIfAbsent("Accept", "application/json");
        return exchange("GET", pathAndQuery, null, null, h);
    }

    /** An ISO 20022 message with the legacy live/demo selector. */
    public Response post(String path, byte[] xml, boolean demoMode) {
        return post(path, xml, demoMode ? RequestMode.DEMO : RequestMode.LIVE);
    }

    /** An ISO 20022 message, routed using its per-request mode. */
    public Response post(String path, byte[] xml, RequestMode mode) {
        Map<String, String> headers = new HashMap<>();
        if (mode.demoMode()) {
            headers.put(DEMO_MODE, "true");
        } else if (mode.mockMode()) {
            headers.put(TEST_MODE, "true");
        }
        return exchange("POST", path, xml, "application/xml", headers);
    }

    /** A JSON request, e.g. a service request. */
    public Response postJson(String path, byte[] json, Map<String, String> headers) {
        return exchange("POST", path, json, "application/json", headers);
    }

    private Response exchange(String method, String pathAndQuery, byte[] body, String contentType, Map<String, String> headers) {
        URI uri = uri(pathAndQuery);
        RequestMode mode = RequestMode.fromHeaders(headers.get(TEST_MODE), headers.get(DEMO_MODE));
        if (mockDownstream || mode.mockMode()) {
            String mockBody = method.equals("GET")
                    ? "{\"mock\":true,\"path\":\"" + pathAndQuery + "\"}"
                    : "{\"status\":\"ACCEPTED_FOR_PROCESSING\",\"mock\":true}";
            int status = method.equals("GET") ? 200 : 202;
            return new Response(status, mockBody.getBytes(StandardCharsets.UTF_8),
                    Map.of("content-type", "application/json", "cache-control", "no-store"));
        }
        int attempts = Math.max(0, gateway.retries()) + 1;
        for (int attempt = 1; ; attempt++) {
            HttpRequest.Builder b = HttpRequest.newBuilder(uri).timeout(gateway.timeout())
                    .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofByteArray(body));
            if (contentType != null) {
                b.header("Content-Type", contentType);
            }
            headers.forEach((k, v) -> { if (v != null) b.header(k, v); });
            Response r;
            try {
                r = send(b.build());
            } catch (UnavailableException e) {
                if (attempt >= attempts) {
                    throw e;
                }
                pause(backoff(attempt));
                continue;
            }
            if (attempt < attempts && (r.status() == 429 || r.status() == 502 || r.status() == 503 || r.status() == 504)) {
                log.info("NexusPay answered {} to {} {}; retrying", r.status(), method, uri.getPath().replaceAll("[\\r\\n]", "_"));
                pause(r.header("retry-after").map(NexusGatewayClient::seconds).orElse(backoff(attempt)));
                continue;
            }
            return r;
        }
    }

    private static Duration backoff(int attempt) {
        return Duration.ofMillis(250L << (attempt - 1));
    }

    /** Retry-After in seconds, capped at 5 so a PSP is never kept waiting long. */
    private static Duration seconds(String retryAfter) {
        try {
            return Duration.ofSeconds(Math.min(5, Math.max(0, Long.parseLong(retryAfter.trim()))));
        } catch (NumberFormatException e) {
            return Duration.ofSeconds(1);
        }
    }

    private static void pause(Duration d) {
        try {
            Thread.sleep(d);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new UnavailableException("interrupted", e);
        }
    }

    private URI uri(String pathAndQuery) {
        if (!SAFE_PATH.matcher(pathAndQuery).matches() || pathAndQuery.contains("..") || pathAndQuery.contains("%2")) {
            throw new IllegalArgumentException("not a NexusPay API path: " + pathAndQuery);
        }
        return URI.create(base + pathAndQuery);
    }

    private Response send(HttpRequest request) {
        try {
            HttpResponse<byte[]> r = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
            Map<String, String> headers = new HashMap<>();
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
