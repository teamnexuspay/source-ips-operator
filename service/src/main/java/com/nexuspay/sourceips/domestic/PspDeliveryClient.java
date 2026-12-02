package com.nexuspay.sourceips.domestic;

import com.nexuspay.sourceips.gatewayclient.NexusGatewayClient;
import com.nexuspay.sourceips.gatewayclient.NexusPayProperties;
import com.nexuspay.sourceips.gatewayclient.RequestMode;
import com.nexuspay.sourceips.journal.MessageJournal;
import com.nexuspay.sourceips.translation.MessageInfo;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Delivers NexusPay's answers (acmt.024, pacs.002, admi.002) to the PSP's own {@code /iso20022/<message>} endpoint,
 * in the background, retrying network errors and 5xx answers a few times.
 */
@Component
public class PspDeliveryClient {

    private static final Logger log = LoggerFactory.getLogger(PspDeliveryClient.class);
    private static final Duration[] BACKOFF = {Duration.ZERO, Duration.ofSeconds(1), Duration.ofSeconds(2), Duration.ofSeconds(4)};

    private final NexusPayProperties properties;
    private final MessageJournal journal;
    private final boolean mockDownstream;
    private final HttpClient http = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(5)).build();

    public PspDeliveryClient(NexusPayProperties properties, MessageJournal journal,
                             @Value("${source-ips.mock-downstream:false}") boolean mockDownstream) {
        this.properties = properties;
        this.journal = journal;
        this.mockDownstream = mockDownstream;
    }

    /** Starts delivery; returns at once. {@code endpoint} is e.g. "pacs002". */
    public void deliver(String pspBic, String endpoint, MessageInfo info, byte[] xml, boolean demoMode) {
        deliver(pspBic, endpoint, info, xml, demoMode ? RequestMode.DEMO : RequestMode.LIVE);
    }

    public void deliver(String pspBic, String endpoint, MessageInfo info, byte[] xml, RequestMode mode) {
        Optional<URI> base = properties.psp(pspBic);
        if (base.isEmpty()) {
            log.warn("No URL for PSP {}: {} {} kept in the journal, not delivered", pspBic, endpoint, info.msgId());
            return;
        }
        deliverTo(base.get(), pspBic, endpoint, info, xml, mode);
    }

    /** To a participant at {@code base} (a PSP or the SAP); returns at once. */
    public void deliverTo(URI base, String bic, String endpoint, MessageInfo info, byte[] xml, boolean demoMode) {
        deliverTo(base, bic, endpoint, info, xml, demoMode ? RequestMode.DEMO : RequestMode.LIVE);
    }

    public void deliverTo(URI base, String bic, String endpoint, MessageInfo info, byte[] xml, RequestMode mode) {
        if (mockDownstream || mode.mockMode()) {
            log.info("Mock delivery to participant {} for {} {}", bic, endpoint, info.msgId());
            journal.record(MessageJournal.Direction.SENT, info, bic, mode.demoMode(), xml);
            return;
        }
        URI target = URI.create(base.toString().replaceAll("/+$", "") + "/iso20022/" + endpoint);
        Thread.ofVirtual().name("deliver-" + endpoint).start(() -> send(target, bic, info, xml, mode));
    }

    /** To every configured PSP, e.g. an admi.004 availability notice. */
    public void deliverToAll(String endpoint, MessageInfo info, byte[] xml) {
        deliverToAll(endpoint, info, xml, RequestMode.LIVE);
    }

    public void deliverToAll(String endpoint, MessageInfo info, byte[] xml, RequestMode mode) {
        properties.pspBics().forEach(bic -> deliver(bic, endpoint, info, xml, mode));
    }

    private void send(URI target, String pspBic, MessageInfo info, byte[] xml, RequestMode mode) {
        HttpRequest.Builder request = HttpRequest.newBuilder(target).timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/xml").POST(HttpRequest.BodyPublishers.ofByteArray(xml));
        if (mode.demoMode()) {
            request.header(NexusGatewayClient.DEMO_MODE, "true");
        } else if (mode.mockMode()) {
            request.header(NexusGatewayClient.TEST_MODE, "true");
        }
        for (Duration wait : BACKOFF) {
            try {
                Thread.sleep(wait);
                int status = http.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
                if (status / 100 == 2) {
                    journal.record(MessageJournal.Direction.SENT, info, pspBic, mode.demoMode(), xml);
                    return;
                }
                if (status / 100 == 4) {
                    log.warn("PSP {} refused {} {}: {}", pspBic, info.message().messageName(), info.msgId(), status);
                    return;
                }
                log.info("PSP {} answered {} to {}; retrying", pspBic, status, info.msgId());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception e) {
                log.info("PSP {} unreachable for {}: {}; retrying", pspBic, info.msgId(), e.toString());
            }
        }
        log.warn("Gave up delivering {} {} to PSP {}", info.message().messageName(), info.msgId(), pspBic);
    }
}
