package com.nexuspay.sourceips.endpoints;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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
 * The operator between a fake NexusPay gateway and a fake PSP, over real HTTP, with a throwaway PostgreSQL (needs Docker).
 * Samples are the worked example from contracts/samples, with fresh IDs per test.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("demo")
@Import(RelayEndToEndTests.Postgres.class)
class RelayEndToEndTests {

    @TestConfiguration(proxyBeanMethods = false)
    static class Postgres {
        @Bean
        @ServiceConnection
        PostgreSQLContainer postgres() {
            return new PostgreSQLContainer("postgres:18");
        }
    }

    /** A tiny HTTP server that records requests and answers with whatever it is told. */
    static final class Fake {
        record Request(String method, String path, Map<String, String> headers, String body) { }

        final HttpServer server;
        final BlockingQueue<Request> received = new LinkedBlockingQueue<>();
        volatile int status = 202;
        volatile String body = "{\"status\":\"ACCEPTED_FOR_PROCESSING\"}";
        volatile Map<String, String> headers = Map.of();
        /** When true, connections are dropped without an answer, like a gateway that is down. */
        volatile boolean down;

        Fake() {
            try {
                server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
            server.createContext("/", ex -> {
                if (down) {
                    ex.close();
                    return;
                }
                Map<String, String> h = new HashMap<>();
                ex.getRequestHeaders().forEach((k, v) -> h.put(k.toLowerCase(), v.getFirst()));
                received.add(new Request(ex.getRequestMethod(), ex.getRequestURI().toString(), h,
                        new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
                byte[] out = body.getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().add("Content-Type", "application/json");
                headers.forEach((k, v) -> ex.getResponseHeaders().add(k, v));
                ex.sendResponseHeaders(status, out.length == 0 ? -1 : out.length);
                if (out.length > 0) {
                    ex.getResponseBody().write(out);
                }
                ex.close();
            });
            server.start();
        }

        String url() { return "http://127.0.0.1:" + server.getAddress().getPort(); }

        Request next() throws InterruptedException {
            Request r = received.poll(10, TimeUnit.SECONDS);
            assertNotNull(r, "nothing received");
            return r;
        }

        void respond(int status, String body, Map<String, String> headers) {
            this.status = status;
            this.body = body;
            this.headers = headers;
        }
    }

    static final Fake HUB = new Fake();
    static final Fake PSP = new Fake();
    static final AtomicInteger SEQ = new AtomicInteger(100);

    @DynamicPropertySource
    static void endpoints(DynamicPropertyRegistry r) {
        r.add("nexuspay.gateway.base-url", HUB::url);
        r.add("nexuspay.psps.SRCPDEFFXXX", PSP::url);
    }

    @AfterAll
    static void stop() {
        HUB.server.stop(0);
        PSP.server.stop(0);
    }

    @Autowired
    Environment env;

    final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

    @BeforeEach
    void reset() {
        HUB.down = false;
        HUB.received.clear();
        PSP.received.clear();
        HUB.respond(202, "{\"status\":\"ACCEPTED_FOR_PROCESSING\"}", Map.of());
        PSP.respond(202, "", Map.of());
    }

    @Test
    void redirectsRootToSwaggerUi() throws Exception {
        HttpResponse<String> response = get("/");

        assertEquals(302, response.statusCode());
        assertEquals("/swagger-ui/index.html", response.headers().firstValue("location").orElse(null));
    }

    /** A contracts/samples message with this test's own Message IDs, Verification ID and UETR. */
    static String sample(String name, int seq, UUID uetr) throws IOException {
        return Files.readString(Path.of("../contracts/samples", name))
                .replace("00000001", String.format("%08d", seq))
                .replace("XXX00001", "XXX" + String.format("%05d", seq))
                .replace("3f2b1c9e-7a4d-4e8b-9c1a-5d6e7f8a9b0c", uetr.toString());
    }

    HttpResponse<String> post(String path, String xml, Map<String, String> headers) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + env.getProperty("local.server.port") + path))
                .header("Content-Type", "application/xml").POST(HttpRequest.BodyPublishers.ofString(xml));
        headers.forEach(b::header);
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    HttpResponse<String> get(String path) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + env.getProperty("local.server.port") + path)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void relaysSetupCallsUnchanged() throws Exception {
        HUB.respond(200, "{\"quotes\":[]}", Map.of("ETag", "\"q1\""));
        HttpResponse<String> r = get("/v1/quotes?sourceCountry=DE&amount=98.50");
        assertEquals(200, r.statusCode());
        assertEquals("{\"quotes\":[]}", r.body());
        assertEquals("\"q1\"", r.headers().firstValue("ETag").orElse(null));
        assertEquals("/v1/quotes?sourceCountry=DE&amount=98.50", HUB.next().path());

        HUB.respond(404, "{\"statusCode\":\"RJCT\",\"reasonCode\":\"BE020\"}", Map.of());
        assertEquals(404, get("/v1/fin-insts/any/BICFI/NOPEXXXXXXX").statusCode());
        assertEquals("/v1/fin-insts/any/BICFI/NOPEXXXXXXX", HUB.next().path());

        // Paths that could leave NexusPay's API are refused before any call.
        assertEquals(400, get("/v1/countries/%2e%2e%2fadmin").statusCode());
        assertNull(HUB.received.poll(300, TimeUnit.MILLISECONDS));
    }

    @Test
    void forwardsAPaymentOnceAndDeliversItsStatusToThePsp() throws Exception {
        int seq = SEQ.incrementAndGet();
        UUID uetr = UUID.randomUUID();
        String pacs008 = sample("pacs.008.001.13_inbound.xml", seq, uetr);

        HttpResponse<String> r = post("/v1/iso20022/pacs008", pacs008, Map.of("X-Test-Mode", "true"));
        assertEquals(202, r.statusCode(), r.body());
        assertTrue(r.body().contains("ACCEPTED_FOR_PROCESSING"), r.body());
        Fake.Request forwarded = HUB.next();
        assertEquals("/v1/iso20022/pacs008", forwarded.path());
        assertEquals(pacs008, forwarded.body());
        assertEquals("true", forwarded.headers().get("x-test-mode"));

        // The same Message ID again: answered, not forwarded twice.
        assertEquals(202, post("/v1/iso20022/pacs008", pacs008, Map.of("X-Test-Mode", "true")).statusCode());
        assertNull(HUB.received.poll(500, TimeUnit.MILLISECONDS));

        // NexusPay's pacs.002 goes to the PSP that sent the payment, still in test mode.
        String pacs002 = sample("pacs.002.001.15_outbound.xml", seq, uetr);
        assertEquals(202, post("/iso20022/pacs002", pacs002, Map.of()).statusCode());
        Fake.Request delivered = PSP.next();
        assertEquals("/iso20022/pacs002", delivered.path());
        assertEquals(pacs002, delivered.body());
        assertEquals("true", delivered.headers().get("x-test-mode"));

        // A pacs.028 for the payment is forwarded; in the wrong mode it is refused.
        String pacs028 = sample("pacs.028.001.06_inbound.xml", seq, uetr);
        assertEquals(409, post("/v1/iso20022/pacs028", pacs028, Map.of()).statusCode());
        assertEquals(202, post("/v1/iso20022/pacs028", pacs028, Map.of("X-Test-Mode", "true")).statusCode());
        assertEquals("/v1/iso20022/pacs028", HUB.next().path());
    }

    @Test
    void rejectsMessagesThatFailTheirXsd() throws Exception {
        HttpResponse<String> r = post("/v1/iso20022/pacs008", "<Document/>", Map.of());
        assertEquals(400, r.statusCode());
        assertTrue(r.body().contains("\"reasonCode\":\"TE001\""), r.body());
        // An acmt.023 sent to the pacs.008 endpoint.
        assertEquals(400, post("/v1/iso20022/pacs008", sample("acmt.023.001.04_inbound.xml", SEQ.incrementAndGet(), UUID.randomUUID()), Map.of()).statusCode());
        assertNull(HUB.received.poll(300, TimeUnit.MILLISECONDS));
    }

    @Test
    void passesBackNexusRefusalsAndLetsThePspResend() throws Exception {
        String pacs008 = sample("pacs.008.001.13_inbound.xml", SEQ.incrementAndGet(), UUID.randomUUID());
        HUB.respond(400, "{\"statusCode\":\"RJCT\",\"reasonCode\":\"AM09\"}", Map.of());
        HttpResponse<String> r = post("/v1/iso20022/pacs008", pacs008, Map.of());
        assertEquals(400, r.statusCode());
        assertTrue(r.body().contains("AM09"), r.body());
        HUB.next();

        HUB.respond(202, "{\"status\":\"ACCEPTED_FOR_PROCESSING\"}", Map.of());
        assertEquals(202, post("/v1/iso20022/pacs008", pacs008, Map.of()).statusCode());
        assertEquals("/v1/iso20022/pacs008", HUB.next().path());
    }

    @Test
    void nexusDownIs503() throws Exception {
        HUB.down = true;
        try {
            HttpResponse<String> r = post("/v1/iso20022/pacs008",
                    sample("pacs.008.001.13_inbound.xml", SEQ.incrementAndGet(), UUID.randomUUID()), Map.of());
            assertEquals(503, r.statusCode());
            assertTrue(r.body().contains("NEXUS_UNAVAILABLE"), r.body());
            assertEquals(503, get("/v1/connectivity/heartbeat").statusCode());
        } finally {
            HUB.down = false;
        }
    }

    @Test
    void recipientCheckWaitsForTheAnswerWhenAsked() throws Exception {
        int seq = SEQ.incrementAndGet();
        String acmt023 = sample("acmt.023.001.04_inbound.xml", seq, UUID.randomUUID());
        String acmt024 = sample("acmt.024.001.04_outbound.xml", seq, UUID.randomUUID());

        // NexusPay answers shortly after it receives the acmt.023.
        Thread nexus = Thread.ofVirtual().start(() -> {
            try {
                HUB.next();
                Thread.sleep(200);
                post("/iso20022/acmt024", acmt024, Map.of());
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        HttpResponse<String> r = post("/v1/iso20022/acmt023", acmt023, Map.of("Prefer", "wait=5"));
        nexus.join();
        assertEquals(200, r.statusCode(), r.body());
        assertEquals(acmt024, r.body());
        // Handed to the waiting call, so not delivered again.
        assertNull(PSP.received.poll(500, TimeUnit.MILLISECONDS));
    }

    @Test
    void recipientCheckAnswerIsDeliveredWithoutWait() throws Exception {
        int seq = SEQ.incrementAndGet();
        assertEquals(202, post("/v1/iso20022/acmt023", sample("acmt.023.001.04_inbound.xml", seq, UUID.randomUUID()), Map.of()).statusCode());
        HUB.next();
        String acmt024 = sample("acmt.024.001.04_outbound.xml", seq, UUID.randomUUID());
        assertEquals(202, post("/iso20022/acmt024", acmt024, Map.of()).statusCode());
        Fake.Request delivered = PSP.next();
        assertEquals("/iso20022/acmt024", delivered.path());
        assertEquals(acmt024, delivered.body());
    }

    @Test
    void heartbeat() throws Exception {
        HUB.respond(200, "{\"status\":\"UP\"}", Map.of());
        HttpResponse<String> r = get("/v1/connectivity/heartbeat");
        assertEquals(200, r.statusCode());
        assertTrue(r.body().contains("\"nexus\":\"UP\""), r.body());
    }
}
