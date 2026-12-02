package com.nexuspay.sourceips.endpoints;

import static com.nexuspay.sourceips.support.FakeHttp.path;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.nexuspay.sourceips.journal.MessageJournal;
import com.nexuspay.sourceips.support.FakeHttp;
import com.nexuspay.sourceips.support.FakeHttp.Answer;
import com.nexuspay.sourceips.support.OperatorTestBase;
import com.nexuspay.sourceips.settlement.SettlementLedger;
import java.net.http.HttpResponse;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** Relaying between the PSPs and NexusPay: setup calls, messages both ways, duplicates, errors and retries. */
class RelayEndToEndTests extends OperatorTestBase {

    @Autowired
    MessageJournal journal;

    @Autowired
    SettlementLedger ledger;

    private static String seq8(int seq) {
        return String.format("%08d", seq);
    }

    private static String vid(int seq) {
        return "XXX" + String.format("%05d", seq);
    }

    @Test
    void redirectsRootToSwaggerUi() throws Exception {
        HttpResponse<String> response = get("/");

        assertEquals(302, response.statusCode());
        assertEquals("/swagger-ui/index.html", response.headers().firstValue("location").orElse(null));
    }

    // ---- payment setup ----

    @Test
    void relaysSetupCallsUnchanged() {
        HUB.route("/v1/quotes", new Answer(200, "{\"quotes\":[]}", "application/json", Map.of("ETag", "\"q1\"")));
        HttpResponse<String> r = get("/v1/quotes?sourceCountry=DE&amount=98.50");
        assertEquals(200, r.statusCode());
        assertEquals("{\"quotes\":[]}", r.body());
        assertEquals("\"q1\"", r.headers().firstValue("ETag").orElse(null));
        assertEquals("/v1/quotes?sourceCountry=DE&amount=98.50", HUB.await(path("/v1/quotes")).path());

        HUB.route("/v1/fin-insts", Answer.json(404, "{\"statusCode\":\"RJCT\",\"reasonCode\":\"BE020\"}"));
        assertEquals(404, get("/v1/fin-insts/any/BICFI/NOPEXXXXXXX").statusCode());
        HUB.await(path("/v1/fin-insts/any/BICFI/NOPEXXXXXXX"));
    }

    @Test
    void quotesAreNeverCached() {
        HUB.route("/v1/quotes", Answer.json(200, "{\"quotes\":[]}"));
        get("/v1/quotes?amount=1");
        get("/v1/quotes?amount=1");
        assertEquals(2, HUB.count(path("/v1/quotes")));
    }

    @Test
    void referenceDataIsCachedAndAnswers304() {
        HUB.route("/v1/countries", new Answer(200, "[{\"countryCode\":\"SG\"}]", "application/json",
                Map.of("ETag", "\"c1\"", "Cache-Control", "max-age=300")));
        assertEquals(200, get("/v1/countries").statusCode());
        HttpResponse<String> again = get("/v1/countries");
        assertEquals(200, again.statusCode());
        assertEquals("[{\"countryCode\":\"SG\"}]", again.body());
        assertEquals(304, get("/v1/countries", Map.of("If-None-Match", "\"c1\"")).statusCode());
        assertEquals(1, HUB.count(path("/v1/countries")));
    }

    @Test
    void noStoreIsNotCached() {
        HUB.route("/v1/fee-formulas", new Answer(200, "{}", "application/json", Map.of("Cache-Control", "no-store")));
        get("/v1/fee-formulas/destination-agent-fee/SG/SGD");
        get("/v1/fee-formulas/destination-agent-fee/SG/SGD");
        assertEquals(2, HUB.count(path("/v1/fee-formulas")));
    }

    @Test
    void refusesPathsThatCouldLeaveTheGatewayApi() {
        assertEquals(400, get("/v1/countries/%2e%2e%2fadmin").statusCode());
        HUB.none(r -> true, 300);
    }

    // ---- messages from the PSP ----

    @Test
    void forwardsAPaymentOnceAndDeliversItsStatusToThePsp() {
        int seq = nextSeq();
        UUID uetr = UUID.randomUUID();
        String pacs008 = sample("pacs.008.001.13_inbound.xml", seq, uetr);

        HttpResponse<String> r = post("/v1/iso20022/pacs008", pacs008, Map.of("X-Demo-Mode", "true"));
        assertEquals(202, r.statusCode(), r.body());
        assertTrue(r.body().contains("ACCEPTED_FOR_PROCESSING"), r.body());
        assertEquals("true", r.headers().firstValue("X-Demo-Mode").orElse(null));
        FakeHttp.Request forwarded = HUB.await(path("/v1/iso20022/pacs008", uetr.toString()));
        assertTrue(forwarded.body().contains(msgId("PS08", seq)), "kept the operator's own Message ID");
        assertEquals("true", forwarded.header("x-demo-mode"));

        // The same Message ID again: answered, not forwarded twice.
        assertEquals(202, post("/v1/iso20022/pacs008", pacs008, Map.of("X-Demo-Mode", "true")).statusCode());
        HUB.none(x -> HUB.count(path("/v1/iso20022/pacs008", uetr.toString())) > 1, 500);

        // NexusPay's pacs.002 goes to the PSP that sent the payment, still in test mode.
        String pacs002 = sample("pacs.002.001.15_outbound.xml", seq, uetr);
        assertEquals(202, post("/iso20022/pacs002", pacs002, Map.of()).statusCode());
        FakeHttp.Request delivered = PSP.await(path("/iso20022/pacs002", uetr.toString()));
        assertEquals(pacs002, delivered.body());
        assertEquals("true", delivered.header("x-demo-mode"));

        // A pacs.028 for the payment is forwarded; in the other mode it is refused.
        String pacs028 = sample("pacs.028.001.06_inbound.xml", seq, uetr);
        assertEquals(409, post("/v1/iso20022/pacs028", pacs028, Map.of()).statusCode());
        assertEquals(202, post("/v1/iso20022/pacs028", pacs028, Map.of("X-Demo-Mode", "true")).statusCode());
        HUB.await(path("/v1/iso20022/pacs028", uetr.toString()));
    }

    @Test
    void setsAcceptanceTimeAndClearingSystem() {
        UUID uetr = UUID.randomUUID();
        String pacs008 = sample("pacs.008.001.13_inbound.xml", nextSeq(), uetr);
        assertEquals(202, post("/v1/iso20022/pacs008", pacs008, Map.of()).statusCode());
        String sent = HUB.await(path("/v1/iso20022/pacs008", uetr.toString())).body();
        assertFalse(sent.contains("<AccptncDtTm>2026-11-28T09:30:00.123Z</AccptncDtTm>"), "AccptncDtTm is the operator's");
        assertTrue(sent.contains("<Cd>TIP</Cd>"), sent);
    }

    @Test
    void reissuesAPspsOwnMessageIdAndMapsTheAnswerBack() {
        int seq = nextSeq();
        UUID uetr = UUID.randomUUID();
        String pspId = "20261128NXPS081" + seq8(seq) + "SRCPDEFFXXXX";
        String pacs008 = sample("pacs.008.001.13_inbound.xml", seq, uetr).replace(msgId("PS08", seq), pspId);
        HttpResponse<String> r = post("/v1/iso20022/pacs008", pacs008, Map.of());
        assertEquals(202, r.statusCode(), r.body());
        assertTrue(r.body().contains(pspId), "the PSP's reference is its own ID");
        String sent = HUB.await(path("/v1/iso20022/pacs008", uetr.toString())).body();
        Matcher m = Pattern.compile("<MsgId>([^<]+)</MsgId>").matcher(sent);
        assertTrue(m.find());
        String operatorId = m.group(1);
        assertNotEquals(pspId, operatorId);
        assertTrue(operatorId.endsWith("SIPSDEFFXXXX"), operatorId);

        // NexusPay answers about the operator's ID; the PSP sees its own.
        String pacs002 = sample("pacs.002.001.15_outbound.xml", seq, uetr).replace(msgId("PS08", seq), operatorId);
        assertEquals(202, post("/iso20022/pacs002", pacs002, Map.of()).statusCode());
        String delivered = PSP.await(path("/iso20022/pacs002", uetr.toString())).body();
        assertTrue(delivered.contains("<OrgnlMsgId>" + pspId + "</OrgnlMsgId>"), delivered);
    }

    @Test
    void refusesAPaymentFromANonMember() {
        String pacs008 = sample("pacs.008.001.13_inbound.xml", nextSeq(), UUID.randomUUID()).replace("SRCPDEFFXXX", "OTHRDEFFXXX");
        HttpResponse<String> r = post("/v1/iso20022/pacs008", pacs008, Map.of());
        assertEquals(403, r.statusCode());
        assertTrue(r.body().contains("AG01"), r.body());
        HUB.none(x -> true, 300);
    }

    @Test
    void rejectsMessagesThatFailTheirXsd() {
        HttpResponse<String> r = post("/v1/iso20022/pacs008", "<Document/>", Map.of());
        assertEquals(400, r.statusCode());
        assertTrue(r.body().contains("\"reasonCode\":\"TE001\""), r.body());
        // An acmt.023 sent to the pacs.008 endpoint.
        assertEquals(400, post("/v1/iso20022/pacs008", sample("acmt.023.001.04_inbound.xml", nextSeq(), UUID.randomUUID()), Map.of()).statusCode());
        HUB.none(x -> true, 300);
    }

    @Test
    void mockModeAcceptsWithoutSettlementOrDownstreamCalls() {
        UUID uetr = UUID.randomUUID();
        HttpResponse<String> r = post("/v1/iso20022/pacs008", sample("pacs.008.001.13_inbound.xml", nextSeq(), uetr),
                Map.of("X-Test-Mode", "true"));
        assertEquals(202, r.statusCode());
        assertEquals("true", r.headers().firstValue("X-Test-Mode").orElse(null));
        assertTrue(ledger.leg(uetr).isEmpty());
        HttpResponse<String> mockSetup = get("/v1/countries", Map.of("X-Test-Mode", "true"));
        assertEquals(200, mockSetup.statusCode());
        assertTrue(mockSetup.body().contains("\"mock\":true"), mockSetup.body());
        HUB.none(x -> true, 300);
    }

    @Test
    void rejectsConflictingModeHeaders() {
        HttpResponse<String> r = get("/v1/countries", Map.of("X-Test-Mode", "true", "X-Demo-Mode", "true"));
        assertEquals(400, r.statusCode());
        assertTrue(r.body().contains("AMBIGUOUS_MODE"), r.body());
        HUB.none(x -> true, 300);
    }

    @Test
    void refusesOtherContentTypes() {
        String pacs008 = sample("pacs.008.001.13_inbound.xml", nextSeq(), UUID.randomUUID());
        assertEquals(415, post("/v1/iso20022/pacs008", pacs008, "text/plain", Map.of()).statusCode());
    }

    @Test
    void passesBackNexusRefusalsAndLetsThePspResend() {
        UUID uetr = UUID.randomUUID();
        String pacs008 = sample("pacs.008.001.13_inbound.xml", nextSeq(), uetr);
        HUB.once(Answer.json(400, "{\"statusCode\":\"RJCT\",\"reasonCode\":\"AM09\"}"));
        HttpResponse<String> r = post("/v1/iso20022/pacs008", pacs008, Map.of());
        assertEquals(400, r.statusCode());
        assertTrue(r.body().contains("AM09"), r.body());

        assertEquals(202, post("/v1/iso20022/pacs008", pacs008, Map.of()).statusCode());
        assertEquals(2, HUB.count(path("/v1/iso20022/pacs008", uetr.toString())));
    }

    @Test
    void retriesBusyAndUnavailableAnswers() {
        UUID uetr = UUID.randomUUID();
        HUB.once(new Answer(429, "", "application/json", Map.of("Retry-After", "0")));
        HUB.once(Answer.json(503, ""));
        assertEquals(202, post("/v1/iso20022/pacs008", sample("pacs.008.001.13_inbound.xml", nextSeq(), uetr), Map.of()).statusCode());
        assertEquals(3, HUB.count(path("/v1/iso20022/pacs008", uetr.toString())));
    }

    @Test
    void nexusDownIs503AndTheMessageCanBeSentAgain() {
        UUID uetr = UUID.randomUUID();
        String pacs008 = sample("pacs.008.001.13_inbound.xml", nextSeq(), uetr);
        HUB.down = true;
        HttpResponse<String> r = post("/v1/iso20022/pacs008", pacs008, Map.of());
        assertEquals(503, r.statusCode());
        assertTrue(r.body().contains("NEXUS_UNAVAILABLE"), r.body());
        assertTrue(r.headers().firstValue("Retry-After").isPresent());
        assertEquals(503, get("/v1/connectivity/heartbeat").statusCode());
        HUB.down = false;
        assertEquals(202, post("/v1/iso20022/pacs008", pacs008, Map.of()).statusCode());
        HUB.await(path("/v1/iso20022/pacs008", uetr.toString()));
    }

    // ---- recipient checks ----

    @Test
    void recipientCheckWaitsForTheAnswerWhenAsked() throws Exception {
        int seq = nextSeq();
        String acmt023 = sample("acmt.023.001.04_inbound.xml", seq, UUID.randomUUID());
        String acmt024 = sample("acmt.024.001.04_outbound.xml", seq, UUID.randomUUID());
        Thread nexus = Thread.ofVirtual().start(() -> {
            HUB.await(path("/v1/iso20022/acmt023", vid(seq)));
            post("/iso20022/acmt024", acmt024, Map.of());
        });
        HttpResponse<String> r = post("/v1/iso20022/acmt023", acmt023, Map.of("Prefer", "wait=5"));
        nexus.join();
        assertEquals(200, r.statusCode(), r.body());
        assertEquals(acmt024, r.body());
        PSP.none(path("/iso20022/acmt024", vid(seq)), 500);
    }

    @Test
    void recipientCheckThatTimesOutIsDeliveredLater() {
        int seq = nextSeq();
        HttpResponse<String> r = post("/v1/iso20022/acmt023", sample("acmt.023.001.04_inbound.xml", seq, UUID.randomUUID()), Map.of("Prefer", "wait=1"));
        assertEquals(202, r.statusCode());
        String acmt024 = sample("acmt.024.001.04_outbound.xml", seq, UUID.randomUUID());
        assertEquals(202, post("/iso20022/acmt024", acmt024, Map.of()).statusCode());
        assertEquals(acmt024, PSP.await(path("/iso20022/acmt024", vid(seq))).body());
    }

    @Test
    void recipientCheckAnswerIsDeliveredWithoutWait() {
        int seq = nextSeq();
        assertEquals(202, post("/v1/iso20022/acmt023", sample("acmt.023.001.04_inbound.xml", seq, UUID.randomUUID()), Map.of()).statusCode());
        String acmt024 = sample("acmt.024.001.04_outbound.xml", seq, UUID.randomUUID());
        assertEquals(202, post("/iso20022/acmt024", acmt024, Map.of()).statusCode());
        assertEquals(acmt024, PSP.await(path("/iso20022/acmt024", vid(seq))).body());
    }

    // ---- deliveries from NexusPay ----

    @Test
    void deliversAnAdmi002ForThePspsMessage() {
        int seq = nextSeq();
        UUID uetr = UUID.randomUUID();
        assertEquals(202, post("/v1/iso20022/pacs008", sample("pacs.008.001.13_inbound.xml", seq, uetr), Map.of()).statusCode());
        String admi002 = sample("admi.002.001.01_outbound.xml", seq, uetr)
                .replace("20261128NXPS021" + seq8(seq) + "DIPSSGSGXXXX", msgId("PS08", seq));
        assertTrue(admi002.contains(msgId("PS08", seq)), admi002);
        assertEquals(202, post("/iso20022/admi002", admi002, Map.of()).statusCode());
        PSP.await(path("/iso20022/admi002", msgId("PS08", seq)));
    }

    @Test
    void aRetriedDeliveryReachesThePspOnce() {
        int seq = nextSeq();
        UUID uetr = UUID.randomUUID();
        post("/v1/iso20022/pacs008", sample("pacs.008.001.13_inbound.xml", seq, uetr), Map.of());
        String pacs002 = sample("pacs.002.001.15_outbound.xml", seq, uetr);
        assertEquals(202, post("/iso20022/pacs002", pacs002, Map.of()).statusCode());
        assertEquals(202, post("/iso20022/pacs002", pacs002, Map.of()).statusCode());
        PSP.await(path("/iso20022/pacs002", uetr.toString()));
        PSP.none(x -> PSP.count(path("/iso20022/pacs002", uetr.toString())) > 1, 500);
    }

    @Test
    void matchesByMessageIdWhenTheUetrIsUnknown() {
        int seq = nextSeq();
        post("/v1/iso20022/pacs008", sample("pacs.008.001.13_inbound.xml", seq, UUID.randomUUID()), Map.of());
        UUID other = UUID.randomUUID();
        assertEquals(202, post("/iso20022/pacs002", sample("pacs.002.001.15_outbound.xml", seq, other), Map.of()).statusCode());
        PSP.await(path("/iso20022/pacs002", other.toString()));
    }

    @Test
    void anUncorrelatedMessageIsRejectedBackWithAdmi002() {
        int seq = nextSeq();
        String pacs002 = sample("pacs.002.001.15_outbound.xml", seq, UUID.randomUUID()).replace("SRCPDEFFXXX", "OTHRDEFFXXX")
                .replace(msgId("PS08", seq), "20261128NXPS08199999999OTHRDEFFXXXX");
        assertEquals(202, post("/iso20022/pacs002", pacs002, Map.of()).statusCode());
        String theirId = "20261128NXPS021" + seq8(seq) + "NXGWSGSGXXXX";
        FakeHttp.Request admi = HUB.await(path("/v1/iso20022/admi002", theirId));
        assertTrue(admi.body().contains("<RjctgPtyRsn>AG09</RjctgPtyRsn>"), admi.body());
        PSP.none(path("/iso20022/pacs002", theirId), 300);
    }

    @Test
    void retriesThePspOnServerErrors() throws Exception {
        int seq = nextSeq();
        UUID uetr = UUID.randomUUID();
        post("/v1/iso20022/pacs008", sample("pacs.008.001.13_inbound.xml", seq, uetr), Map.of());
        PSP.once(Answer.json(503, ""));
        post("/iso20022/pacs002", sample("pacs.002.001.15_outbound.xml", seq, uetr), Map.of());
        PSP.await(x -> PSP.count(path("/iso20022/pacs002", uetr.toString())) == 2);
        String id = "20261128NXPS021" + seq8(seq) + "NXGWSGSGXXXX";
        for (int i = 0; i < 50 && journal.count(MessageJournal.Direction.SENT, "pacs.002.001.15", id) == 0; i++) {
            Thread.sleep(100);
        }
        assertEquals(1, journal.count(MessageJournal.Direction.SENT, "pacs.002.001.15", id));
    }

    @Test
    void stopsOnAPspRefusal() {
        int seq = nextSeq();
        UUID uetr = UUID.randomUUID();
        post("/v1/iso20022/pacs008", sample("pacs.008.001.13_inbound.xml", seq, uetr), Map.of());
        PSP.fallback(Answer.json(400, ""));
        post("/iso20022/pacs002", sample("pacs.002.001.15_outbound.xml", seq, uetr), Map.of());
        PSP.await(path("/iso20022/pacs002", uetr.toString()));
        PSP.none(x -> PSP.count(path("/iso20022/pacs002", uetr.toString())) > 1, 2000);
    }

    // ---- connectivity ----

    @Test
    void heartbeatAndHealth() {
        HUB.route("/v1/connectivity/heartbeat", Answer.json(200, "{\"status\":\"UP\"}"));
        HttpResponse<String> r = get("/v1/connectivity/heartbeat");
        assertEquals(200, r.statusCode());
        assertTrue(r.body().contains("\"nexus\":\"UP\""), r.body());
        HttpResponse<String> h = post("/v1/connectivity/health", "{\"message\":\"ping\"}", "application/json", Map.of());
        assertEquals(200, h.statusCode());
        assertTrue(h.body().contains("\"message\":\"ping\""), h.body());
    }
}
