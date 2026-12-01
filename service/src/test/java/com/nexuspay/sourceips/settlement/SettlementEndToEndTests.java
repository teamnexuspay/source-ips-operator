package com.nexuspay.sourceips.settlement;

import static com.nexuspay.sourceips.support.FakeHttp.path;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.nexuspay.sourceips.settlement.SettlementLedger.Book;
import com.nexuspay.sourceips.support.FakeHttp;
import com.nexuspay.sourceips.support.FakeHttp.Answer;
import com.nexuspay.sourceips.support.OperatorTestBase;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** The first leg (Source PSP to the FX provider's account at the Source SAP), its end, and chasing it. */
class SettlementEndToEndTests extends OperatorTestBase {

    private static final String PSP_ACCOUNT = "SRCPDEFFXXX";
    private static final String FXP_ACCOUNT = "FXPEUR0001";
    private static final BigDecimal AMOUNT = new BigDecimal("98.50");

    @Autowired
    SettlementLedger ledger;

    @Autowired
    StatusChaser chaser;

    private BigDecimal psp(Book b) { return ledger.balance(b, PSP_ACCOUNT); }

    private BigDecimal fxp(Book b) { return ledger.balance(b, FXP_ACCOUNT); }

    private String status(UUID uetr) { return ledger.leg(uetr).map(SettlementLedger.Leg::status).orElse("NONE"); }

    @Test
    void settlesThePaymentAndFinalisesItOnAccc() {
        int seq = nextSeq();
        UUID uetr = UUID.randomUUID();
        BigDecimal psp0 = psp(Book.LIVE), fxp0 = fxp(Book.LIVE);
        assertEquals(202, post("/v1/iso20022/pacs008", sample("pacs.008.001.13_inbound.xml", seq, uetr), Map.of()).statusCode());
        assertEquals(psp0.subtract(AMOUNT), psp(Book.LIVE));
        assertEquals(fxp0.add(AMOUNT), fxp(Book.LIVE));
        assertEquals("PENDING", status(uetr));

        post("/iso20022/pacs002", sample("pacs.002.001.15_outbound.xml", seq, uetr), Map.of());
        assertEquals("FINAL", status(uetr));
        assertEquals(psp0.subtract(AMOUNT), psp(Book.LIVE));
    }

    @Test
    void reversesOnRjct() {
        int seq = nextSeq();
        UUID uetr = UUID.randomUUID();
        BigDecimal psp0 = psp(Book.LIVE), fxp0 = fxp(Book.LIVE);
        post("/v1/iso20022/pacs008", sample("pacs.008.001.13_inbound.xml", seq, uetr), Map.of());
        String rjct = sample("pacs.002.001.15_outbound.xml", seq, uetr).replace("<TxSts>ACCC</TxSts>",
                "<TxSts>RJCT</TxSts><StsRsnInf><Rsn><Cd>AB05</Cd></Rsn></StsRsnInf>");
        assertEquals(202, post("/iso20022/pacs002", rjct, Map.of()).statusCode());
        assertEquals("REVERSED", status(uetr));
        assertEquals(psp0, psp(Book.LIVE));
        assertEquals(fxp0, fxp(Book.LIVE));
        PSP.await(path("/iso20022/pacs002", uetr.toString()));
    }

    @Test
    void aDuplicateRejectionDoesNotReverseTheOriginal() {
        int seq = nextSeq();
        UUID uetr = UUID.randomUUID();
        post("/v1/iso20022/pacs008", sample("pacs.008.001.13_inbound.xml", seq, uetr), Map.of());
        BigDecimal after = psp(Book.LIVE);
        String dupl = sample("pacs.002.001.15_outbound.xml", seq, uetr).replace("<TxSts>ACCC</TxSts>",
                "<TxSts>RJCT</TxSts><StsRsnInf><Rsn><Cd>DUPL</Cd></Rsn></StsRsnInf>");
        post("/iso20022/pacs002", dupl, Map.of());
        assertEquals("PENDING", status(uetr));
        assertEquals(after, psp(Book.LIVE));
    }

    @Test
    void testPaymentsUseTheTestBook() {
        UUID uetr = UUID.randomUUID();
        BigDecimal live = psp(Book.LIVE), test = psp(Book.TEST);
        post("/v1/iso20022/pacs008", sample("pacs.008.001.13_inbound.xml", nextSeq(), uetr), Map.of("X-Test-Mode", "true"));
        assertEquals(live, psp(Book.LIVE));
        assertEquals(test.subtract(AMOUNT), psp(Book.TEST));
        assertEquals(Book.TEST, ledger.leg(uetr).orElseThrow().book());
    }

    @Test
    void insufficientFundsIsRejectedBeforeNexusPay() {
        UUID uetr = UUID.randomUUID();
        BigDecimal psp0 = psp(Book.LIVE);
        String big = sample("pacs.008.001.13_inbound.xml", nextSeq(), uetr)
                .replace("<IntrBkSttlmAmt Ccy=\"EUR\">98.50</IntrBkSttlmAmt>", "<IntrBkSttlmAmt Ccy=\"EUR\">5000000.00</IntrBkSttlmAmt>");
        assertEquals(202, post("/v1/iso20022/pacs008", big, Map.of()).statusCode());
        FakeHttp.Request rjct = PSP.await(path("/iso20022/pacs002", uetr.toString()));
        assertTrue(rjct.body().contains("<TxSts>RJCT</TxSts>") && rjct.body().contains("<Cd>AM04</Cd>"), rjct.body());
        HUB.none(path("/v1/iso20022/pacs008", uetr.toString()), 300);
        assertEquals(psp0, psp(Book.LIVE));
        assertEquals("NONE", status(uetr));
    }

    @Test
    void anUnknownFxpAccountIsRejected() {
        UUID uetr = UUID.randomUUID();
        String unknown = sample("pacs.008.001.13_inbound.xml", nextSeq(), uetr).replace(FXP_ACCOUNT, "FXPEUR9999");
        post("/v1/iso20022/pacs008", unknown, Map.of());
        assertTrue(PSP.await(path("/iso20022/pacs002", uetr.toString())).body().contains("<Cd>AC01</Cd>"));
        HUB.none(path("/v1/iso20022/pacs008", uetr.toString()), 300);
    }

    @Test
    void aRefusalReversesAndACorrectedResendSettlesAgain() {
        UUID uetr = UUID.randomUUID();
        BigDecimal psp0 = psp(Book.LIVE);
        String pacs008 = sample("pacs.008.001.13_inbound.xml", nextSeq(), uetr);
        HUB.once(Answer.json(400, "{\"statusCode\":\"RJCT\",\"reasonCode\":\"AM09\"}"));
        assertEquals(400, post("/v1/iso20022/pacs008", pacs008, Map.of()).statusCode());
        assertEquals(psp0, psp(Book.LIVE));
        assertEquals("NONE", status(uetr));

        assertEquals(202, post("/v1/iso20022/pacs008", pacs008, Map.of()).statusCode());
        assertEquals(psp0.subtract(AMOUNT), psp(Book.LIVE));
        assertEquals("PENDING", status(uetr));
    }

    @Test
    void nexusUnreachableKeepsTheLegPending() {
        UUID uetr = UUID.randomUUID();
        BigDecimal psp0 = psp(Book.LIVE);
        HUB.down = true;
        assertEquals(503, post("/v1/iso20022/pacs008", sample("pacs.008.001.13_inbound.xml", nextSeq(), uetr), Map.of()).statusCode());
        HUB.down = false;
        assertEquals("PENDING", status(uetr));
        assertEquals(psp0.subtract(AMOUNT), psp(Book.LIVE));
    }

    @Test
    void theSourceSapReviewsBeforeNexusPayAndIsToldTheResult() {
        int seq = nextSeq();
        UUID uetr = UUID.randomUUID();
        post("/v1/iso20022/pacs008", sample("pacs.008.001.13_inbound.xml", seq, uetr), Map.of());
        SAP.await(path("/iso20022/pacs008", uetr.toString()));
        HUB.await(path("/v1/iso20022/pacs008", uetr.toString()));
        post("/iso20022/pacs002", sample("pacs.002.001.15_outbound.xml", seq, uetr), Map.of());
        SAP.await(path("/iso20022/pacs002", uetr.toString()));
    }

    @Test
    void aSapRejectionReleasesTheFundsAndTellsThePsp() {
        int seq = nextSeq();
        UUID uetr = UUID.randomUUID();
        BigDecimal psp0 = psp(Book.LIVE), fxp0 = fxp(Book.LIVE);
        SAP.once(new Answer(200, sample("pacs.002.001.15_outbound.xml", seq, uetr).replace("<TxSts>ACCC</TxSts>",
                "<TxSts>RJCT</TxSts><StsRsnInf><Rsn><Cd>RR04</Cd></Rsn></StsRsnInf>"), "application/xml", Map.of()));
        assertEquals(202, post("/v1/iso20022/pacs008", sample("pacs.008.001.13_inbound.xml", seq, uetr), Map.of()).statusCode());
        assertTrue(PSP.await(path("/iso20022/pacs002", uetr.toString())).body().contains("<Cd>RR04</Cd>"));
        HUB.none(path("/v1/iso20022/pacs008", uetr.toString()), 300);
        assertEquals(psp0, psp(Book.LIVE));
        assertEquals(fxp0, fxp(Book.LIVE));
        assertEquals("NONE", status(uetr));
    }

    @Test
    void aSilentSapIsATimeout() {
        UUID uetr = UUID.randomUUID();
        SAP.down = true;
        post("/v1/iso20022/pacs008", sample("pacs.008.001.13_inbound.xml", nextSeq(), uetr), Map.of());
        assertTrue(PSP.await(path("/iso20022/pacs002", uetr.toString())).body().contains("<Cd>AB06</Cd>"));
        HUB.none(path("/v1/iso20022/pacs008", uetr.toString()), 300);
    }

    @Test
    void chasesAPaymentWithNoFinalStatus() {
        UUID uetr = UUID.randomUUID();
        post("/v1/iso20022/pacs008", sample("pacs.008.001.13_inbound.xml", nextSeq(), uetr), Map.of());
        assertTrue(chaser.chase(Duration.ZERO) >= 1);
        FakeHttp.Request pacs028 = HUB.await(path("/v1/iso20022/pacs028", uetr.toString()));
        assertTrue(pacs028.body().contains("SIPSDEFFXXXX</MsgId>"), pacs028.body());
        assertEquals(1, ledger.leg(uetr).orElseThrow().statusRequests());
        // Not again within the interval.
        chaser.chase(Duration.ZERO);
        assertEquals(1, ledger.leg(uetr).orElseThrow().statusRequests());
    }
}
