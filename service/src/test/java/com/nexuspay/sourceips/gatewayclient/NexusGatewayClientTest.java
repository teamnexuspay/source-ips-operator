package com.nexuspay.sourceips.gatewayclient;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.nexuspay.sourceips.support.FakeHttp;
import com.nexuspay.sourceips.support.FakeHttp.Answer;
import java.net.URI;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** The client on its own: which paths it accepts, retries and when it gives up. */
class NexusGatewayClientTest {

    private final FakeHttp hub = new FakeHttp();

    private NexusGatewayClient client(int retries) {
        var props = new NexusPayProperties("SIPSDEFFXXX", "TIP",
                new NexusPayProperties.Gateway(URI.create(hub.url()), null, Duration.ofSeconds(2), retries), Map.of(), null, null);
        return new NexusGatewayClient(props, () -> null);
    }

    @AfterEach
    void stop() {
        hub.close();
    }

    @Test
    void onlyNexusApiPaths() {
        NexusGatewayClient c = client(0);
        for (String bad : new String[] {"/admin", "/v1/../admin", "//evil.example/v1/x", "/v1/countries/%2e%2e", "/v1/x?a=<b>"}) {
            assertThrows(IllegalArgumentException.class, () -> c.get(bad, Map.of()), bad);
        }
        hub.fallback(Answer.json(200, "{}"));
        assertEquals(200, c.get("/v1/fees-and-amounts/DE/EUR/SG/SGD/EUR/98.50/1.3774?finInstIdType=BICFI&finInstId=SRCPDEFFXXX", Map.of()).status());
    }

    @Test
    void retriesThenAnswers() {
        hub.once(Answer.json(502, ""));
        hub.once(Answer.json(504, ""));
        hub.fallback(Answer.json(202, "{}"));
        assertEquals(202, client(2).post("/v1/iso20022/pacs008", "<x/>".getBytes(), false).status());
        assertEquals(3, hub.received().size());
    }

    @Test
    void givesUpAfterItsRetries() {
        hub.fallback(Answer.json(503, ""));
        assertEquals(503, client(1).post("/v1/iso20022/pacs008", "<x/>".getBytes(), false).status());
        assertEquals(2, hub.received().size());
        hub.down = true;
        assertThrows(NexusGatewayClient.UnavailableException.class, () -> client(1).get("/v1/countries", Map.of()));
    }

    @Test
    void doesNotRetryClientErrors() {
        hub.fallback(Answer.json(400, "{}"));
        assertEquals(400, client(2).post("/v1/iso20022/pacs008", "<x/>".getBytes(), true).status());
        assertEquals(1, hub.received().size());
        assertEquals("true", hub.received().getFirst().header("x-demo-mode"));
    }
}
