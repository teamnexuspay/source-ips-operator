package com.nexuspay.sourceips.settlement;

import com.nexuspay.sourceips.gatewayclient.NexusGatewayClient;
import com.nexuspay.sourceips.gatewayclient.NexusPayProperties;
import com.nexuspay.sourceips.iso20022.NexusMessage;
import com.nexuspay.sourceips.journal.MessageJournal;
import com.nexuspay.sourceips.translation.MessageBuilder;
import com.nexuspay.sourceips.translation.MessageInfo;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Exceptions flow (README 6.4): a payment still without a final status after {@code status-request-after} is chased
 * with a pacs.028; NexusPay answers with a pacs.002, handled like any other. At most {@code max-status-requests}
 * per payment, one per {@code status-request-interval}; after that the leg stays PENDING for the operator.
 */
@Component
public class StatusChaser {

    private static final Logger log = LoggerFactory.getLogger(StatusChaser.class);

    private final SettlementLedger ledger;
    private final MessageBuilder builder;
    private final NexusGatewayClient nexus;
    private final MessageJournal journal;
    private final NexusPayProperties properties;
    private final Clock clock;

    public StatusChaser(SettlementLedger ledger, MessageBuilder builder, NexusGatewayClient nexus, MessageJournal journal,
                        NexusPayProperties properties, Clock clock) {
        this.ledger = ledger;
        this.builder = builder;
        this.nexus = nexus;
        this.journal = journal;
        this.properties = properties;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${nexuspay.settlement.check-every-ms:15000}", initialDelayString = "${nexuspay.settlement.check-every-ms:15000}")
    public void scheduled() {
        chase(properties.settlement().statusRequestAfter());
    }

    /** Sends a pacs.028 for each due payment; returns how many were sent. */
    public int chase(Duration olderThan) {
        Instant now = clock.instant();
        NexusPayProperties.Settlement s = properties.settlement();
        int sent = 0;
        for (SettlementLedger.Leg leg : ledger.dueForStatusRequest(now.minus(olderThan), now.minus(s.statusRequestInterval()), s.maxStatusRequests())) {
            try {
                byte[] xml = builder.pacs028(leg.uetr());
                MessageInfo info = MessageInfo.read(NexusMessage.PACS_028_INBOUND, xml);
                boolean test = leg.book() == SettlementLedger.Book.TEST;
                NexusGatewayClient.Response r = nexus.post("/v1/iso20022/pacs028", xml, test);
                ledger.statusRequested(leg.uetr());
                if (r.ok()) {
                    journal.recordSent(info, info.msgId(), leg.pspBic(), test, xml);
                    sent++;
                } else {
                    log.warn("pacs.028 for {} refused: {} {}", leg.uetr(), r.status(), r.text());
                }
            } catch (RuntimeException e) {
                log.warn("pacs.028 for {} not sent: {}", leg.uetr(), e.toString());
            }
        }
        return sent;
    }
}
