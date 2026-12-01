package com.nexuspay.sourceips.operations;

import static com.nexuspay.sourceips.support.FakeHttp.path;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.nexuspay.sourceips.support.FakeHttp;
import com.nexuspay.sourceips.support.FakeHttp.Answer;
import com.nexuspay.sourceips.support.OperatorTestBase;
import java.net.http.HttpResponse;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The operator console: availability, directory, book, Track and Trace, data feed, Service Desk, reconciliation. */
class OperationsEndToEndTests extends OperatorTestBase {

    @Test
    void announcesPlannedDowntimeWithAdmi004() {
        HttpResponse<String> r = post("/ops/availability",
                "{\"eventCode\":\"PIDN\",\"eventTime\":\"2026-12-24T01:00:00.000Z\",\"expectedDurationHours\":2,\"description\":\"Planned maintenance\"}",
                "application/json", Map.of());
        assertEquals(202, r.statusCode(), r.body());
        FakeHttp.Request sent = HUB.await(path("/v1/iso20022/admi004"));
        assertTrue(sent.body().contains("<EvtCd>PIDN</EvtCd>") && sent.body().contains("EXPECTED_DURATION=PT2H"), sent.body());
        assertTrue(get("/ops/availability").body().contains("\"eventCode\":\"PIDN\""));
    }

    @Test
    void refusesBadAvailabilityRequests() {
        assertEquals(400, post("/ops/availability", "{\"eventCode\":\"SIDN\"}", "application/json", Map.of()).statusCode());
        assertEquals(400, post("/ops/availability", "{\"eventCode\":\"XXXX\"}", "application/json", Map.of()).statusCode());
        assertEquals(202, post("/ops/availability", "{\"eventCode\":\"EIDN\"}", "application/json", Map.of()).statusCode());
    }

    @Test
    void recordsNexusAvailabilityAndTellsThePsps() {
        String admi004 = sample("admi.004.001.02_outbound.xml", nextSeq(), UUID.randomUUID())
                .replace("Planned downtime of a destination IPS", "Planned downtime " + UUID.randomUUID());
        assertEquals(202, post("/iso20022/admi004", admi004, Map.of()).statusCode());
        PSP.await(path("/iso20022/admi004", "PDDN"));
        assertTrue(get("/ops/availability").body().contains("\"eventCode\":\"PDDN\""));
    }

    @Test
    void listsParticipantsAndAccounts() {
        assertTrue(get("/ops/participants").body().contains("SRCPDEFFXXX"));
        assertTrue(get("/ops/settlement/accounts?book=DEMO").body().contains("FXPEUR0001"));
        assertEquals(400, get("/ops/settlement/accounts?book=NOPE").statusCode());
    }

    @Test
    void trackAndTraceShowsNexusAndTheFirstLeg() {
        UUID uetr = UUID.randomUUID();
        post("/v1/iso20022/pacs008", sample("pacs.008.001.13_inbound.xml", nextSeq(), uetr), Map.of());
        HUB.route("/v1/track-and-trace/", Answer.json(200, "{\"uetr\":\"" + uetr + "\",\"status\":\"PDNG\"}"));
        HttpResponse<String> r = get("/ops/track-and-trace/" + uetr);
        assertEquals(200, r.statusCode(), r.body());
        assertTrue(r.body().contains("\"status\":\"PDNG\"") && r.body().contains("\"sourceLeg\"") && r.body().contains("PENDING"), r.body());
        assertEquals(200, get("/ops/settlement/legs/" + uetr).statusCode());
        assertEquals(400, get("/ops/track-and-trace/not-a-uuid").statusCode());
    }

    @Test
    void passesTheDataFeedAndServiceRequestsThrough() {
        HUB.route("/v1/operational-transactions", Answer.json(200, "{\"items\":[]}"));
        HttpResponse<String> feed = get("/ops/operational-transactions?fromDate=20261201&toDate=20261202");
        assertEquals(200, feed.statusCode());
        assertEquals("/v1/operational-transactions?fromDate=20261201&toDate=20261202", HUB.await(path("/v1/operational-transactions")).path());

        HUB.route("/v1/service-requests", Answer.json(202, "{\"requestId\":\"SR1\",\"status\":\"RECEIVED\"}"));
        String key = UUID.randomUUID().toString();
        HttpResponse<String> sr = post("/ops/service-requests", "{\"category\":\"INCIDENT_AND_AVAILABILITY\",\"requestCode\":\"PLANNED_DOWNTIME\"}",
                "application/json", Map.of("Idempotency-Key", key));
        assertEquals(202, sr.statusCode());
        FakeHttp.Request got = HUB.await(path("/v1/service-requests"));
        assertEquals(key, got.header("idempotency-key"));
        assertTrue(got.body().contains("PLANNED_DOWNTIME"));
    }

    @Test
    void reconcilesTheCamt054Report() {
        int seq = nextSeq();
        UUID ours = UUID.randomUUID();
        UUID unknown = UUID.randomUUID();
        post("/v1/iso20022/pacs008", sample("pacs.008.001.13_inbound.xml", seq, ours), Map.of());
        post("/iso20022/pacs002", sample("pacs.002.001.15_outbound.xml", seq, ours), Map.of());

        String day = LocalDate.now(ZoneOffset.UTC).format(DateTimeFormatter.BASIC_ISO_DATE);
        HUB.route("/v1/camt054", Answer.json(200, "{\"manifest\":{\"files\":["
                + "{\"name\":\"f1.xml\",\"url\":\"https://gateway.example/v1/reports/download/f1.xml?expires=1\\u0026sig=abc\"},"
                + "{\"name\":\"f2.xml\",\"url\":\"https://gateway.example/v1/reports/download/f2.xml?expires=1\\u0026sig=def\"}]}}"));
        HUB.route("/v1/reports/download/f1.xml", new Answer(200, sample("camt.054.001.13_outbound.xml", seq, ours), "application/xml", Map.of()));
        HUB.route("/v1/reports/download/f2.xml", new Answer(200, sample("camt.054.001.13_outbound.xml", nextSeq(), unknown), "application/xml", Map.of()));

        HttpResponse<String> r = post("/ops/reconciliation/" + day, "", "application/json", Map.of());
        assertEquals(200, r.statusCode(), r.body());
        assertTrue(r.body().contains("\"reportEntries\":2"), r.body());
        assertTrue(r.body().contains("\"matched\":1"), r.body());
        assertTrue(r.body().contains("\"uetr\":\"" + unknown + "\",\"kind\":\"NOT_IN_LEDGER\""), r.body());
        assertTrue(!r.body().contains("\"uetr\":\"" + ours + "\""), r.body());
        // The download went to the configured gateway, never to the link's host.
        assertEquals("/v1/reports/download/f1.xml?expires=1&sig=abc", HUB.await(path("/v1/reports/download/f1.xml")).path());
        assertEquals(200, get("/ops/reconciliation/" + day).statusCode());
    }

    @Test
    void reconciliationNotReadyIsRecorded() {
        HUB.route("/v1/camt054", Answer.json(409, "{\"statusCode\":\"RJCT\",\"reasonCode\":\"BE902\"}"));
        HttpResponse<String> r = post("/ops/reconciliation/20261130", "", "application/json", Map.of());
        assertTrue(r.body().contains("\"status\":\"NOT_READY\""), r.body());
        assertEquals(400, post("/ops/reconciliation/2026-11-30", "", "application/json", Map.of()).statusCode());
    }
}
