package com.nexuspay.sourceips.endpoints;

import com.nexuspay.sourceips.domestic.PspDeliveryClient;
import com.nexuspay.sourceips.domestic.SapConnector;
import com.nexuspay.sourceips.gatewayclient.NexusGatewayClient;
import com.nexuspay.sourceips.iso20022.NexusMessage;
import com.nexuspay.sourceips.journal.MessageJournal;
import com.nexuspay.sourceips.journal.MessageJournal.Direction;
import com.nexuspay.sourceips.participants.ParticipantDirectory;
import com.nexuspay.sourceips.settlement.SettlementLedger;
import com.nexuspay.sourceips.translation.MessageBuilder;
import com.nexuspay.sourceips.translation.MessageInfo;
import com.nexuspay.sourceips.translation.OutboundTranslator;
import com.nexuspay.sourceips.translation.XmlDoc;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * ISO 20022 messages from the PSPs: checked against the Nexus XSD, from a member PSP, journaled, made this operator's
 * own (Message ID, acceptance time), forwarded to NexusPay and answered {@code 202}. The same Message ID again is
 * answered {@code 202} without forwarding it twice. A pacs.008 settles the first leg before it is forwarded.
 */
@RestController
public class PspMessagesController {

    private static final Logger log = LoggerFactory.getLogger(PspMessagesController.class);
    private static final Pattern WAIT = Pattern.compile("wait=(\\d+)");
    static final int MAX_WAIT_SECONDS = 10;

    private final IsoMessages iso;
    private final MessageJournal journal;
    private final NexusGatewayClient nexus;
    private final LookupWaiters waiters;
    private final ParticipantDirectory participants;
    private final OutboundTranslator translator;
    private final SettlementLedger ledger;
    private final MessageBuilder builder;
    private final PspDeliveryClient psps;
    private final SapConnector sap;

    public PspMessagesController(IsoMessages iso, MessageJournal journal, NexusGatewayClient nexus, LookupWaiters waiters,
                                 ParticipantDirectory participants, OutboundTranslator translator, SettlementLedger ledger,
                                 MessageBuilder builder, PspDeliveryClient psps, SapConnector sap) {
        this.iso = iso;
        this.journal = journal;
        this.nexus = nexus;
        this.waiters = waiters;
        this.participants = participants;
        this.translator = translator;
        this.ledger = ledger;
        this.builder = builder;
        this.psps = psps;
        this.sap = sap;
    }

    /** Recipient check. With {@code Prefer: wait=n} (n ≤ 10) the acmt.024 is answered here with 200 if it comes in time. */
    @PostMapping(path = "/v1/iso20022/acmt023", consumes = {"application/xml", "text/xml"})
    public ResponseEntity<Object> acmt023(@RequestBody byte[] xml,
                                          @RequestHeader(value = NexusGatewayClient.DEMO_MODE, required = false) String demoModeHeader,
                                          @RequestHeader(value = "Prefer", required = false) String prefer) {
        MessageInfo info = iso.check(NexusMessage.ACMT_023_INBOUND, xml);
        requireMember(info.pspBic());
        boolean demoMode = IsoMessages.demoMode(demoModeHeader);
        int wait = waitSeconds(prefer);
        if (wait == 0) {
            return relay(NexusMessage.ACMT_023_INBOUND, "acmt023", info, xml, demoMode, info.pspBic());
        }
        CompletableFuture<byte[]> answerFuture = waiters.register(info.ref());
        ResponseEntity<Object> accepted;
        try {
            accepted = relay(NexusMessage.ACMT_023_INBOUND, "acmt023", info, xml, demoMode, info.pspBic());
        } catch (RuntimeException e) {
            waiters.drop(info.ref(), answerFuture);
            throw e;
        }
        if (accepted.getStatusCode() != HttpStatus.ACCEPTED) {
            waiters.drop(info.ref(), answerFuture);
            return accepted;
        }
        Optional<byte[]> answer = waiters.await(info.ref(), answerFuture, Duration.ofSeconds(wait));
        return answer.<ResponseEntity<Object>>map(a -> ResponseEntity.ok()
                        .contentType(MediaType.APPLICATION_XML)
                        .header(NexusGatewayClient.DEMO_MODE, String.valueOf(demoMode))
                        .body(a))
                .orElse(accepted);
    }

    /**
     * A payment (spec 11.4.2): settle the first leg, have the Source SAP review it, then forward. If the PSP's account
     * cannot pay or the SAP rejects, nothing is forwarded and the PSP gets a pacs.002 RJCT (AM04 funds, AC01 unknown
     * account, AM03 currency, or the SAP's reason). If NexusPay
     * refuses it, the leg is reversed; if NexusPay cannot be reached, the leg stays pending (the payment may have
     * arrived) and is chased with pacs.028.
     */
    @PostMapping(path = "/v1/iso20022/pacs008", consumes = {"application/xml", "text/xml"})
    public ResponseEntity<Object> pacs008(@RequestBody byte[] xml,
                                          @RequestHeader(value = NexusGatewayClient.DEMO_MODE, required = false) String demoModeHeader) {
        MessageInfo info = iso.check(NexusMessage.PACS_008_INBOUND, xml);
        requireMember(info.pspBic());
        boolean demoMode = IsoMessages.demoMode(demoModeHeader);
        if (!journal.record(Direction.RECEIVED, info, info.pspBic(), demoMode, xml)) {
            return IsoMessages.accepted(info.msgId(), demoMode);
        }
        XmlDoc d = XmlDoc.parse(xml);
        String currency = d.first("IntrBkSttlmAmt").map(e -> e.getAttribute("Ccy")).orElse("");
        BigDecimal amount = new BigDecimal(d.text("IntrBkSttlmAmt"));
        String fxpAccount = Optional.ofNullable(d.text("IntrmyAgt1Acct", "Id", "Othr", "Id")).orElse(d.text("IntrmyAgt1Acct", "Id", "IBAN"));
        SettlementLedger.Outcome outcome = ledger.settle(info.uetr(), SettlementLedger.Book.of(demoMode), info.pspBic(),
                fxpAccount, amount, currency, info.msgId());
        if (outcome.refused()) {
            log.info("pacs.008 {} refused before NexusPay: {}", info.msgId(), outcome);
            rejectToPsp(info, d, outcome.reasonCode(), demoMode);
            return IsoMessages.accepted(info.msgId(), demoMode);
        }
        boolean settledNow = outcome == SettlementLedger.Outcome.SETTLED;
        OutboundTranslator.Prepared out = translator.prepare(NexusMessage.PACS_008_INBOUND, xml);
        if (settledNow) {
            // Spec 11.4.2 steps 5-7: the Source SAP reviews it for the FX provider; on reject, release and tell the PSP.
            SapConnector.Review review = sap.review(out.xml(), demoMode);
            if (!review.accepted()) {
                log.info("pacs.008 {} rejected by the Source SAP: {}", info.msgId(), review.reason());
                ledger.reverseAndRelease(info.uetr(), "REJECTED_BY_SAP " + review.reason());
                rejectToPsp(info, d, review.reason(), demoMode);
                return IsoMessages.accepted(info.msgId(), demoMode);
            }
        }
        ResponseEntity<Object> answer = send("pacs008", info, out, demoMode, info.pspBic());
        if (settledNow && answer.getStatusCode().is4xxClientError()) {
            ledger.reverseAndRelease(info.uetr(), "REFUSED_BY_NEXUS_" + answer.getStatusCode().value());
        }
        return answer;
    }

    private void rejectToPsp(MessageInfo info, XmlDoc d, String reason, boolean demoMode) {
        byte[] rjct = builder.pacs002Reject(info.msgId(), d.text("GrpHdr", "CreDtTm"), d.text("PmtId", "EndToEndId"),
                info.uetr(), reason, info.pspBic());
        psps.deliver(info.pspBic(), "pacs002", MessageInfo.read(NexusMessage.PACS_002_OUTBOUND, rjct), rjct, demoMode);
    }

    /** Status request for a payment with no final status yet. */
    @PostMapping(path = "/v1/iso20022/pacs028", consumes = {"application/xml", "text/xml"})
    public ResponseEntity<Object> pacs028(@RequestBody byte[] xml,
                                          @RequestHeader(value = NexusGatewayClient.DEMO_MODE, required = false) String demoModeHeader) {
        MessageInfo info = iso.check(NexusMessage.PACS_028_INBOUND, xml);
        boolean demoMode = IsoMessages.demoMode(demoModeHeader);
        // pacs.028 names no PSP: it belongs to the PSP that sent the payment.
        Optional<MessageJournal.Original> payment = journal.paymentByUetr(info.uetr());
        if (payment.isPresent() && payment.get().demoMode() != demoMode) {
            throw new ApiException(HttpStatus.CONFLICT, "TE003", "DEMO_MODE_MISMATCH", "X-Demo-Mode differs from the payment's own");
        }
        String psp = info.pspBic() != null ? info.pspBic() : payment.map(MessageJournal.Original::pspBic).orElse(null);
        return relay(NexusMessage.PACS_028_INBOUND, "pacs028", info, xml, demoMode, psp);
    }

    private void requireMember(String bic) {
        if (!participants.isActivePsp(bic)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "AG01", "UNKNOWN_PARTICIPANT", "the instructing agent is not an active PSP of this IPS");
        }
    }

    /** Journal, then send; a duplicate is answered without sending. */
    private ResponseEntity<Object> relay(NexusMessage message, String endpoint, MessageInfo info, byte[] xml, boolean demoMode, String psp) {
        if (!journal.record(Direction.RECEIVED, info, psp, demoMode, xml)) {
            return IsoMessages.accepted(info.msgId(), demoMode); // a duplicate: already forwarded
        }
        return send(endpoint, info, translator.prepare(message, xml), demoMode, psp);
    }

    /** Sends a journaled message on; on failure the journal entry is taken back so the PSP can send it again. */
    private ResponseEntity<Object> send(String endpoint, MessageInfo info, OutboundTranslator.Prepared out, boolean demoMode, String psp) {
        NexusGatewayClient.Response r;
        try {
            r = nexus.post("/v1/iso20022/" + endpoint, out.xml(), demoMode);
        } catch (NexusGatewayClient.UnavailableException e) {
            journal.forget(Direction.RECEIVED, info);
            throw e;
        }
        if (!r.ok()) {
            journal.forget(Direction.RECEIVED, info); // refused: the PSP may correct it and send it again
            ResponseEntity.BodyBuilder back = ResponseEntity.status(r.status());
            r.headers().forEach(back::header);
            return back.body(r.body());
        }
        journal.recordSent(info, out.msgId(), psp, demoMode, out.xml());
        return IsoMessages.accepted(info.msgId(), demoMode);
    }

    static int waitSeconds(String prefer) {
        if (prefer == null) {
            return 0;
        }
        Matcher m = WAIT.matcher(prefer);
        return m.find() ? Math.min(Integer.parseInt(m.group(1)), MAX_WAIT_SECONDS) : 0;
    }
}
