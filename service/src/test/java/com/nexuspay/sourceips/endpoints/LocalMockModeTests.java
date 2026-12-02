package com.nexuspay.sourceips.endpoints;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("local")
@TestPropertySource(properties = {
        "nexuspay.gateway.base-url=http://127.0.0.1:1",
        "nexuspay.psps.SRCPDEFFXXX=http://127.0.0.1:1",
        "nexuspay.source-sap.url=http://127.0.0.1:1"
})
class LocalMockModeTests {

    @Autowired
    Environment env;

    @Autowired
    JdbcClient jdbc;

    @Test
    void mocksGatewayAndPspCallsWithInMemoryDatabase() throws Exception {
        HttpClient client = HttpClient.newHttpClient();
        URI base = URI.create("http://127.0.0.1:" + env.getProperty("local.server.port"));
        HttpRequest request = HttpRequest.newBuilder(base.resolve("/v1/countries")).GET().build();

        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());

        assertEquals(200, response.statusCode());
        assertTrue(response.body().contains("\"mock\":true"), response.body());
        assertTrue(response.body().contains("\"path\":\"/v1/countries\""), response.body());

        String pacs008 = Files.readString(Path.of("../contracts/samples/pacs.008.001.13_inbound.xml"));
        HttpRequest payment = HttpRequest.newBuilder(base.resolve("/v1/iso20022/pacs008"))
                .header("Content-Type", "application/xml")
                .POST(HttpRequest.BodyPublishers.ofString(pacs008))
                .build();
        assertEquals(202, client.send(payment, HttpResponse.BodyHandlers.ofString()).statusCode());

        String pacs002 = Files.readString(Path.of("../contracts/samples/pacs.002.001.15_outbound.xml"));
        HttpRequest delivery = HttpRequest.newBuilder(base.resolve("/iso20022/pacs002"))
                .header("Content-Type", "application/xml")
                .POST(HttpRequest.BodyPublishers.ofString(pacs002))
                .build();
        assertEquals(202, client.send(delivery, HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(1L, jdbc.sql("""
                select count(*) from message_log
                where direction = 'SENT' and message_name = 'pacs.002.001.15'
                """).query(Long.class).single());
    }
}
