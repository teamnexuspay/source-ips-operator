package com.nexuspay.sourceips.endpoints;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.nexuspay.sourceips.support.FakeHttp;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:source_ips_operator_mock_mode_tests;MODE=PostgreSQL;DB_CLOSE_DELAY=-1"})
@ActiveProfiles("mock")
class MockProfileModeTests {

    private static final FakeHttp HUB = new FakeHttp();

    @DynamicPropertySource
    static void endpoints(DynamicPropertyRegistry registry) {
        registry.add("nexuspay.gateway.base-url", HUB::url);
        registry.add("nexuspay.reconciliation.cron", () -> "-");
    }

    @Autowired
    Environment env;

    @BeforeEach
    void resetHub() {
        HUB.reset();
    }

    @AfterAll
    static void stopHub() {
        HUB.close();
    }

    @Test
    void mockProfileUsesH2AndModeHeadersOverrideItsOutboundBehavior() throws Exception {
        assertTrue(env.getProperty("spring.datasource.url").startsWith("jdbc:h2:"));
        HUB.route("/v1/countries", FakeHttp.Answer.json(200, "{\"source\":\"hub\"}"));
        HttpClient client = HttpClient.newHttpClient();
        URI base = URI.create("http://127.0.0.1:" + env.getProperty("local.server.port"));

        HttpResponse<String> live = client.send(HttpRequest.newBuilder(base.resolve("/v1/countries")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals("{\"source\":\"hub\"}", live.body());
        assertNull(HUB.await(FakeHttp.path("/v1/countries")).header("x-demo-mode"));

        HttpRequest demoRequest = HttpRequest.newBuilder(base.resolve("/v1/countries"))
                .header("X-Demo-Mode", "true").GET().build();
        assertEquals("{\"source\":\"hub\"}", client.send(demoRequest, HttpResponse.BodyHandlers.ofString()).body());
        assertEquals("true", HUB.received().getLast().header("x-demo-mode"));

        HttpRequest mockRequest = HttpRequest.newBuilder(base.resolve("/v1/countries"))
                .header("X-Test-Mode", "true").GET().build();
        HttpResponse<String> mock = client.send(mockRequest, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, mock.statusCode());
        assertTrue(mock.body().contains("\"mock\":true"), mock.body());
        assertEquals(2, HUB.received().size());
    }
}
