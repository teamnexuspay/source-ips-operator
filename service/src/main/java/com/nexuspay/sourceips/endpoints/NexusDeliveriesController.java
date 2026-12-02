package com.nexuspay.sourceips.endpoints;

import com.nexuspay.sourceips.domestic.PspDeliveryClient;
import com.nexuspay.sourceips.domestic.SapConnector;
import com.nexuspay.sourceips.gatewayclient.NexusGatewayClient;
import com.nexuspay.sourceips.gatewayclient.NexusPayProperties;
import com.nexuspay.sourceips.gatewayclient.RequestMode;
import com.nexuspay.sourceips.iso20022.NexusMessage;
import com.nexuspay.sourceips.iso20022.NexusTime;
import com.nexuspay.sourceips.journal.MessageJournal;
import com.nexuspay.sourceips.journal.MessageJournal.Direction;
import com.nexuspay.sourceips.journal.MessageJournal.Original;
import com.nexuspay.sourceips.operations.AvailabilityLog;
import com.nexuspay.sourceips.settlement.SettlementLedger;
import com.nexuspay.sourceips.translation.MessageBuilder;
import com.nexuspay.sourceips.translation.MessageInfo;
import com.nexuspay.sourceips.translation.OutboundTranslator;
import com.nexuspay.sourceips.translation.XmlDoc;
import java.util.Optional;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * Called by the NexusPay gateway: the answers to the PSPs' messages and availability notices. Each is checked,
 * journaled, answered {@code 202} and delivered to the PSP of the original message. A message that matches nothing
 * and names no PSP this operator serves is rejected back to NexusPay with admi.002 AG09. A {@code 4xx} here is final for
 * NexusPay; a {@code 5xx} makes it retry.
 */
@RestController
public class NexusDeliveriesController {

    private static final Logger log = LoggerFactory.getLogger(NexusDeliveriesController.class);

    private final IsoMessages iso;
    private final MessageJournal journal;
    private final PspDeliveryClient psps;
    private final LookupWaiters waiters;
    private final SettlementLedger ledger;
    private final OutboundTranslator translator;
    private final MessageBuilder builder;
    private final NexusGatewayClient nexus;
    private final NexusPayProperties properties;
    private final AvailabilityLog availability;
    private final SapConnector sap;

    public NexusDeliveriesController(IsoMessages iso, MessageJournal journal, PspDeliveryClient psps, LookupWaiters waiters,
                                     SettlementLedger ledger, OutboundTranslator translator, MessageBuilder builder,
                                     NexusGatewayClient nexus, NexusPayProperties properties, AvailabilityLog availability,
                                     SapConnector sap) {
        this.iso = iso;
        this.journal = journal;
        this.psps = psps;
        this.waiters = waiters;
        this.ledger = ledger;
        this.translator = translator;
        this.builder = builder;
        this.nexus = nexus;
        this.properties = properties;
        this.availability = availability;
        this.sap = sap;
    }

    @PostMapping(path = "/iso20022/acmt024", consumes = {"application/xml", "text/xml"})
    public ResponseEntity<Object> acmt024(@RequestBody byte[] xml,
                                          @RequestHeader(value = NexusGatewayClient.DEMO_MODE, required = false) String demoMode,
                                          @RequestHeader(value = NexusGatewayClient.TEST_MODE, required = false) String testMode) {
        MessageInfo info = iso.check(NexusMessage.ACMT_024_OUTBOUND, xml);
        Optional<Original> original = journal.lookupByRef("acmt.023.001.04", info.ref());
        return receive("acmt024", info, original, xml, testMode, demoMode, () -> xml, () -> waiters.complete(info.ref(), xml));
    }

    /** ACCC finalises the first leg; RJCT or BLCK reverses it (not for DUPL: that refers to a second copy). */
    @PostMapping(path = "/iso20022/pacs002", consumes = {"application/xml", "text/xml"})
    public ResponseEntity<Object> pacs002(@RequestBody byte[] xml,
                                          @RequestHeader(value = NexusGatewayClient.DEMO_MODE, required = false) String demoMode,
                                          @RequestHeader(value = NexusGatewayClient.TEST_MODE, required = false) String testMode) {
        MessageInfo info = iso.check(NexusMessage.PACS_002_OUTBOUND, xml);
        Optional<Original> original = journal.paymentByUetr(info.uetr()).or(() -> journal.byMsgId(info.ref()));
        Supplier<byte[]> forPsp = () -> journal.pspMsgIdFor(info.ref())
                .map(id -> translator.mapBack(NexusMessage.PACS_002_OUTBOUND, xml, id, "OrgnlGrpInf", "OrgnlMsgId")).orElse(xml);
        RequestMode mode = mode(original, testMode, demoMode);
        return receive("pacs002", info, original, xml, mode, forPsp, () -> {
            if (!mode.mockMode()) {
                settle(info, xml);
            }
            sap.notify(info, xml, mode); // the SAP finalises or reverses the FX provider's credit
            return false;
        });
    }

    @PostMapping(path = "/iso20022/admi002", consumes = {"application/xml", "text/xml"})
    public ResponseEntity<Object> admi002(@RequestBody byte[] xml,
                                          @RequestHeader(value = NexusGatewayClient.DEMO_MODE, required = false) String demoMode,
                                          @RequestHeader(value = NexusGatewayClient.TEST_MODE, required = false) String testMode) {
        MessageInfo info = iso.check(NexusMessage.ADMI_002_OUTBOUND, xml);
        Optional<Original> original = journal.byMsgId(info.ref());
        Supplier<byte[]> forPsp = () -> journal.pspMsgIdFor(info.ref())
                .map(id -> translator.mapBack(NexusMessage.ADMI_002_OUTBOUND, xml, id, "RltdRef", "Ref")).orElse(xml);
        return receive("admi002", info, original, xml, testMode, demoMode, forPsp, () -> false);
    }

    /** Availability from NexusPay (its own or a destination IPS's): recorded and passed to every PSP. */
    @PostMapping(path = "/iso20022/admi004", consumes = {"application/xml", "text/xml"})
    public ResponseEntity<Object> admi004(@RequestBody byte[] xml,
                                          @RequestHeader(value = NexusGatewayClient.DEMO_MODE, required = false) String demoMode,
                                          @RequestHeader(value = NexusGatewayClient.TEST_MODE, required = false) String testMode) {
        MessageInfo info = iso.check(NexusMessage.ADMI_004_OUTBOUND, xml);
        RequestMode mode = RequestMode.fromHeaders(testMode, demoMode);
        if (journal.record(Direction.RECEIVED, info, null, mode.demoMode(), xml)) {
            XmlDoc d = XmlDoc.parse(xml);
            availability.record(Direction.RECEIVED, d.text("EvtInf", "EvtCd"), d.text("EvtInf", "EvtParam"),
                    d.text("EvtInf", "EvtDesc"), NexusTime.parse(d.text("EvtInf", "EvtTm")));
            psps.deliverToAll("admi004", info, xml, mode);
        }
        return IsoMessages.accepted(info.msgId(), mode);
    }

    private void settle(MessageInfo info, byte[] xml) {
        String status = MessageInfo.text(xml, "TxInfAndSts", "TxSts").orElse("");
        String reason = MessageInfo.text(xml, "StsRsnInf", "Rsn", "Cd").orElse(null);
        switch (status) {
            case "ACCC" -> ledger.finalise(info.uetr());
            case "RJCT", "BLCK" -> {
                if (!"DUPL".equals(reason)) {
                    ledger.reverse(info.uetr(), status + (reason == null ? "" : " " + reason));
                }
            }
            default -> log.info("pacs.002 {} for {}: {} (leg unchanged)", info.msgId(), info.uetr(), status);
        }
    }

    private static RequestMode mode(Optional<Original> original, String testModeHeader, String demoModeHeader) {
        if ("true".equalsIgnoreCase(testModeHeader)) {
            return RequestMode.MOCK;
        }
        return original.map(o -> o.demoMode() ? RequestMode.DEMO : RequestMode.LIVE)
                .orElseGet(() -> RequestMode.fromHeaders(testModeHeader, demoModeHeader));
    }

    /**
     * @param forPsp     the message as the PSP gets it (its own Message IDs mapped back)
     * @param handedOver run once for a new message; true when it went to a waiting call instead (Prefer: wait)
     */
    private ResponseEntity<Object> receive(String endpoint, MessageInfo info, Optional<Original> original, byte[] xml,
                                           String testModeHeader, String demoModeHeader, Supplier<byte[]> forPsp,
                                           java.util.function.BooleanSupplier handedOver) {
        RequestMode mode = mode(original, testModeHeader, demoModeHeader);
        return receive(endpoint, info, original, xml, mode, forPsp, handedOver);
    }

    private ResponseEntity<Object> receive(String endpoint, MessageInfo info, Optional<Original> original, byte[] xml,
                                           RequestMode mode, Supplier<byte[]> forPsp,
                                           java.util.function.BooleanSupplier handedOver) {
        String psp = original.map(Original::pspBic).orElse(info.pspBic());
        if (!journal.record(Direction.RECEIVED, info, psp, mode.demoMode(), xml)) {
            return IsoMessages.accepted(info.msgId(), mode); // NexusPay retried: handled already
        }
        if (original.isEmpty() && properties.psp(psp).isEmpty()) {
            rejectBack(endpoint, info, mode);
            return IsoMessages.accepted(info.msgId(), mode);
        }
        if (!handedOver.getAsBoolean()) {
            psps.deliver(psp, endpoint, info, forPsp.get(), mode);
        }
        return IsoMessages.accepted(info.msgId(), mode);
    }

    /** admi.002 AG09 to NexusPay for a message that matches nothing here (never for an admi.002 itself). */
    private void rejectBack(String endpoint, MessageInfo info, RequestMode mode) {
        if (endpoint.equals("admi002") || info.msgId() == null) {
            log.warn("admi.002 {} matches no message sent from here; kept in the journal", info.ref());
            return;
        }
        try {
            byte[] admi = builder.admi002(info.msgId(), "AG09", "Correlation: no outstanding message for this " + info.message().messageName());
            MessageInfo a = MessageInfo.read(NexusMessage.ADMI_002_INBOUND, admi);
            NexusGatewayClient.Response r = nexus.post("/v1/iso20022/admi002", admi, mode);
            if (r.ok()) {
                journal.recordSent(a, a.msgId(), null, mode.demoMode(), admi);
            } else {
                log.warn("admi.002 AG09 for {} refused: {}", info.msgId(), r.status());
            }
        } catch (RuntimeException e) {
            log.warn("admi.002 AG09 for {} not sent: {}", info.msgId(), e.toString());
        }
    }
}
