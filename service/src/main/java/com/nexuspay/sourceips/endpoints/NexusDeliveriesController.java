package com.nexuspay.sourceips.endpoints;

import com.nexuspay.sourceips.domestic.PspDeliveryClient;
import com.nexuspay.sourceips.gatewayclient.NexusGatewayClient;
import com.nexuspay.sourceips.iso20022.NexusMessage;
import com.nexuspay.sourceips.journal.MessageJournal;
import com.nexuspay.sourceips.journal.MessageJournal.Direction;
import com.nexuspay.sourceips.journal.MessageJournal.Original;
import com.nexuspay.sourceips.translation.MessageInfo;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * Called by the NexusPay gateway: the answers to the PSPs' messages. Each is checked, journaled, answered {@code 202}
 * and delivered to the PSP that sent the original. A {@code 4xx} here is final for NexusPay; a {@code 5xx} makes it retry.
 */
@RestController
public class NexusDeliveriesController {

    private static final Logger log = LoggerFactory.getLogger(NexusDeliveriesController.class);

    private final IsoMessages iso;
    private final MessageJournal journal;
    private final PspDeliveryClient psps;
    private final LookupWaiters waiters;

    public NexusDeliveriesController(IsoMessages iso, MessageJournal journal, PspDeliveryClient psps, LookupWaiters waiters) {
        this.iso = iso;
        this.journal = journal;
        this.psps = psps;
        this.waiters = waiters;
    }

    @PostMapping(path = "/iso20022/acmt024", consumes = {"application/xml", "text/xml"})
    public ResponseEntity<Object> acmt024(@RequestBody byte[] xml,
                                          @RequestHeader(value = NexusGatewayClient.TEST_MODE, required = false) String testMode) {
        MessageInfo info = iso.check(NexusMessage.ACMT_024_OUTBOUND, xml);
        Optional<Original> original = journal.lookupByRef("acmt.023.001.04", info.ref());
        return receive("acmt024", info, original, xml, testMode, () -> waiters.complete(info.ref(), xml));
    }

    /** Stage 3 finalises (ACCC) or reverses (RJCT, BLCK) the first leg here. */
    @PostMapping(path = "/iso20022/pacs002", consumes = {"application/xml", "text/xml"})
    public ResponseEntity<Object> pacs002(@RequestBody byte[] xml,
                                          @RequestHeader(value = NexusGatewayClient.TEST_MODE, required = false) String testMode) {
        MessageInfo info = iso.check(NexusMessage.PACS_002_OUTBOUND, xml);
        Optional<Original> original = journal.paymentByUetr(info.uetr()).or(() -> journal.byMsgId(info.ref()));
        return receive("pacs002", info, original, xml, testMode, () -> false);
    }

    @PostMapping(path = "/iso20022/admi002", consumes = {"application/xml", "text/xml"})
    public ResponseEntity<Object> admi002(@RequestBody byte[] xml,
                                          @RequestHeader(value = NexusGatewayClient.TEST_MODE, required = false) String testMode) {
        MessageInfo info = iso.check(NexusMessage.ADMI_002_OUTBOUND, xml);
        Optional<Original> original = journal.byMsgId(info.ref());
        return receive("admi002", info, original, xml, testMode, () -> false);
    }

    /** {@code handedOver} is true when the answer went to a waiting call instead (Prefer: wait). */
    private ResponseEntity<Object> receive(String endpoint, MessageInfo info, Optional<Original> original, byte[] xml,
                                           String testModeHeader, java.util.function.BooleanSupplier handedOver) {
        boolean testMode = original.map(Original::testMode).orElse(IsoMessages.testMode(testModeHeader));
        String psp = original.map(Original::pspBic).orElse(info.pspBic());
        if (!journal.record(Direction.RECEIVED, info, psp, testMode, xml)) {
            return IsoMessages.accepted(info.msgId(), testMode); // NexusPay retried: delivered already
        }
        if (original.isEmpty()) {
            log.warn("{} {} matches no message from a PSP; delivering by the BIC it names ({})", endpoint, info.msgId(), psp);
        }
        if (!handedOver.getAsBoolean()) {
            psps.deliver(psp, endpoint, info, xml, testMode);
        }
        return IsoMessages.accepted(info.msgId(), testMode);
    }
}
