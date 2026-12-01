package com.nexuspay.sourceips.support;

import com.nexuspay.sourceips.endpoints.SetupCache;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * The whole operator over real HTTP, between a fake NexusPay gateway and a fake PSP, with a throwaway PostgreSQL
 * (needs Docker). Every subclass shares one running service. Samples are the worked example from contracts/samples,
 * with fresh IDs per test.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        // Chasing and reconciliation are triggered by the tests themselves.
        "nexuspay.settlement.status-request-after=1h",
        "nexuspay.reconciliation.cron=-"})
@ActiveProfiles("demo")
@Import(OperatorTestBase.Postgres.class)
public abstract class OperatorTestBase {

    @TestConfiguration(proxyBeanMethods = false)
    static class Postgres {
        @Bean
        @ServiceConnection
        PostgreSQLContainer postgres() {
            return new PostgreSQLContainer("postgres:18");
        }
    }

    protected static final FakeHttp HUB = new FakeHttp();
    protected static final FakeHttp PSP = new FakeHttp();
    protected static final FakeHttp SAP = new FakeHttp();
    private static final AtomicInteger SEQ = new AtomicInteger(100);

    @DynamicPropertySource
    static void endpoints(DynamicPropertyRegistry r) {
        r.add("nexuspay.gateway.base-url", HUB::url);
        r.add("nexuspay.psps.SRCPDEFFXXX", PSP::url);
        r.add("nexuspay.source-sap.url", SAP::url);
    }

    @Autowired
    protected Environment env;

    @Autowired
    protected SetupCache setupCache;

    protected final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

    @BeforeEach
    void resetFakes() {
        HUB.reset();
        PSP.reset();
        SAP.reset();
        setupCache.clear();
    }

    protected static int nextSeq() {
        return SEQ.incrementAndGet();
    }

    /** A contracts/samples message with this test's own Message IDs, Verification ID and UETR. */
    protected static String sample(String name, int seq, UUID uetr) {
        try {
            return Files.readString(Path.of("../contracts/samples", name))
                    .replace("00000001", String.format("%08d", seq))
                    .replace("XXX00001", "XXX" + String.format("%05d", seq))
                    .replace("3f2b1c9e-7a4d-4e8b-9c1a-5d6e7f8a9b0c", uetr.toString());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    protected static String msgId(String type, int seq) {
        return "20261128NX" + type + "1" + String.format("%08d", seq) + "SIPSDEFFXXXX";
    }

    protected String base() {
        return "http://127.0.0.1:" + env.getProperty("local.server.port");
    }

    protected HttpResponse<String> post(String path, String body, Map<String, String> headers) {
        return post(path, body, "application/xml", headers);
    }

    protected HttpResponse<String> post(String path, String body, String contentType, Map<String, String> headers) {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base() + path))
                .header("Content-Type", contentType).POST(HttpRequest.BodyPublishers.ofString(body));
        headers.forEach(b::header);
        return send(b.build());
    }

    protected HttpResponse<String> get(String path) {
        return get(path, Map.of());
    }

    protected HttpResponse<String> get(String path, Map<String, String> headers) {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base() + path));
        headers.forEach(b::header);
        return send(b.build());
    }

    private HttpResponse<String> send(HttpRequest r) {
        try {
            return http.send(r, HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
