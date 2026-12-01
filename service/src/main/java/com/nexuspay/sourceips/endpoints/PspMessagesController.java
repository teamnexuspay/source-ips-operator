package com.nexuspay.sourceips.endpoints;

import com.nexuspay.sourceips.gatewayclient.NexusGatewayClient;
import com.nexuspay.sourceips.iso20022.NexusMessage;
import com.nexuspay.sourceips.journal.MessageJournal;
import com.nexuspay.sourceips.journal.MessageJournal.Direction;
import com.nexuspay.sourceips.translation.MessageInfo;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * ISO 20022 messages from the PSPs: checked against the Nexus XSD, journaled, forwarded to NexusPay and answered
 * {@code 202}. The same Message ID again is answered {@code 202} without forwarding it twice.
 */
@RestController
public class PspMessagesController {

    private static final Pattern WAIT = Pattern.compile("wait=(\\d+)");
    private static final int MAX_WAIT_SECONDS = 10;

    private final IsoMessages iso;
    private final MessageJournal journal;
    private final NexusGatewayClient nexus;
    private final LookupWaiters waiters;

    public PspMessagesController(IsoMessages iso, MessageJournal journal, NexusGatewayClient nexus, LookupWaiters waiters) {
        this.iso = iso;
        this.journal = journal;
        this.nexus = nexus;
        this.waiters = waiters;
    }

    /** Recipient check. With {@code Prefer: wait=n} (n ≤ 10) the acmt.024 is answered here with 200 if it comes in time. */
    @PostMapping(path = "/v1/iso20022/acmt023", consumes = {"application/xml", "text/xml"})
    public ResponseEntity<Object> acmt023(@RequestBody byte[] xml,
                                          @RequestHeader(value = NexusGatewayClient.TEST_MODE, required = false) String testMode,
                                          @RequestHeader(value = "Prefer", required = false) String prefer) {
        MessageInfo info = iso.check(NexusMessage.ACMT_023_INBOUND, xml);
        int wait = waitSeconds(prefer);
        if (wait == 0) {
            return forward("acmt023", info, xml, IsoMessages.testMode(testMode));
        }
        CompletableFuture<byte[]> answerFuture = waiters.register(info.ref());
        ResponseEntity<Object> accepted;
        try {
            accepted = forward("acmt023", info, xml, IsoMessages.testMode(testMode));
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
                        .header(NexusGatewayClient.TEST_MODE, String.valueOf(IsoMessages.testMode(testMode)))
                        .body(a))
                .orElse(accepted);
    }

    /** A payment. Stage 3 settles the first leg here, before forwarding. */
    @PostMapping(path = "/v1/iso20022/pacs008", consumes = {"application/xml", "text/xml"})
    public ResponseEntity<Object> pacs008(@RequestBody byte[] xml,
                                          @RequestHeader(value = NexusGatewayClient.TEST_MODE, required = false) String testMode) {
        MessageInfo info = iso.check(NexusMessage.PACS_008_INBOUND, xml);
        return forward("pacs008", info, xml, IsoMessages.testMode(testMode));
    }

    /** Status request for a payment with no final status yet. */
    @PostMapping(path = "/v1/iso20022/pacs028", consumes = {"application/xml", "text/xml"})
    public ResponseEntity<Object> pacs028(@RequestBody byte[] xml,
                                          @RequestHeader(value = NexusGatewayClient.TEST_MODE, required = false) String testMode) {
        MessageInfo info = iso.check(NexusMessage.PACS_028_INBOUND, xml);
        return forward("pacs028", info, xml, IsoMessages.testMode(testMode));
    }

    private ResponseEntity<Object> forward(String endpoint, MessageInfo info, byte[] xml, boolean testMode) {
        // pacs.028 names no PSP: it belongs to the PSP that sent the payment.
        Optional<MessageJournal.Original> payment = info.pspBic() == null ? journal.paymentByUetr(info.uetr()) : Optional.empty();
        String psp = info.pspBic() != null ? info.pspBic() : payment.map(MessageJournal.Original::pspBic).orElse(null);
        if (payment.isPresent() && payment.get().testMode() != testMode) {
            throw new ApiException(HttpStatus.CONFLICT, "TE003", "TEST_MODE_MISMATCH",
                    "X-Test-Mode differs from the payment's own");
        }
        if (!journal.record(Direction.RECEIVED, info, psp, testMode, xml)) {
            return IsoMessages.accepted(info.msgId(), testMode); // a duplicate: already forwarded
        }
        NexusGatewayClient.Response r;
        try {
            r = nexus.post("/v1/iso20022/" + endpoint, xml, testMode);
        } catch (NexusGatewayClient.UnavailableException e) {
            journal.forget(Direction.RECEIVED, info);
            throw e;
        }
        if (!r.ok()) {
            journal.forget(Direction.RECEIVED, info); // refused: the PSP may correct it and send it again
            ResponseEntity.BodyBuilder out = ResponseEntity.status(r.status());
            r.headers().forEach(out::header);
            return out.body(r.body());
        }
        journal.record(Direction.SENT, info, psp, testMode, xml);
        return IsoMessages.accepted(info.msgId(), testMode);
    }

    private static int waitSeconds(String prefer) {
        if (prefer == null) {
            return 0;
        }
        Matcher m = WAIT.matcher(prefer);
        return m.find() ? Math.min(Integer.parseInt(m.group(1)), MAX_WAIT_SECONDS) : 0;
    }
}
