package com.nexuspay.sourceips.domestic;

import com.nexuspay.sourceips.gatewayclient.NexusGatewayClient;
import com.nexuspay.sourceips.gatewayclient.NexusPayProperties;
import com.nexuspay.sourceips.gatewayclient.RequestMode;
import com.nexuspay.sourceips.translation.MessageInfo;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * The Source SAP's part in a payment (spec 11.4.2): it reviews the pacs.008 for its customer, the FX provider
 * (sanctions screening if required), before the operator sends it to NexusPay; the operator watches its response
 * time; and it is told the final status, so it can finalise or reverse the FX provider's credit.
 *
 * <p>The review is a synchronous {@code POST <url>/iso20022/pacs008}: a 2xx answer accepts, unless its body is a
 * pacs.002 with {@code TxSts} RJCT, whose reason code is used. No answer in time, or another status, rejects with AB06.
 * Without a URL the operator accepts for the SAP (the prototype's simulated SAP).
 */
@Component
public class SapConnector {

    private static final Logger log = LoggerFactory.getLogger(SapConnector.class);

    /** The SAP's decision; {@code reason} is the pacs.002 reason code when it rejects. */
    public record Review(boolean accepted, String reason) {
        static final Review ACCEPTED = new Review(true, null);
    }

    private final NexusPayProperties.SourceSap sap;
    private final PspDeliveryClient delivery;
    private final HttpClient http;
    private final boolean mockDownstream;

    public SapConnector(NexusPayProperties properties, PspDeliveryClient delivery,
                        @Value("${source-ips.mock-downstream:false}") boolean mockDownstream) {
        this.sap = properties.sourceSap();
        this.delivery = delivery;
        this.mockDownstream = mockDownstream;
        this.http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(sap == null ? Duration.ofSeconds(5) : sap.timeout()).build();
    }

    public boolean configured() {
        return sap != null && sap.url() != null && !sap.url().isBlank();
    }

    public Review review(byte[] pacs008, boolean demoMode) {
        return review(pacs008, demoMode ? RequestMode.DEMO : RequestMode.LIVE);
    }

    public Review review(byte[] pacs008, RequestMode mode) {
        if (mockDownstream || mode.mockMode() || !configured()) {
            return Review.ACCEPTED;
        }
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base() + "/iso20022/pacs008")).timeout(sap.timeout())
                .header("Content-Type", "application/xml").POST(HttpRequest.BodyPublishers.ofByteArray(pacs008));
        if (mode.demoMode()) {
            b.header(NexusGatewayClient.DEMO_MODE, "true");
        }
        try {
            HttpResponse<byte[]> r = http.send(b.build(), HttpResponse.BodyHandlers.ofByteArray());
            if (r.statusCode() / 100 != 2) {
                log.info("Source SAP answered {} to a review", r.statusCode());
                return new Review(false, "AB06");
            }
            String body = new String(r.body(), StandardCharsets.UTF_8);
            if (body.contains("<TxSts>RJCT</TxSts>")) {
                return new Review(false, MessageInfo.text(r.body(), "StsRsnInf", "Rsn", "Cd").orElse("AB06"));
            }
            return Review.ACCEPTED;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Review(false, "AB06");
        } catch (Exception e) {
            log.info("Source SAP did not answer a review: {}", e.toString());
            return new Review(false, "AB06");
        }
    }

    /** Tells the SAP the final status (pacs.002), in the background. */
    public void notify(MessageInfo info, byte[] pacs002, boolean demoMode) {
        notify(info, pacs002, demoMode ? RequestMode.DEMO : RequestMode.LIVE);
    }

    public void notify(MessageInfo info, byte[] pacs002, RequestMode mode) {
        if (configured()) {
            delivery.deliverTo(URI.create(base()), sap.bic(), "pacs002", info, pacs002, mode);
        }
    }

    private String base() {
        return sap.url().trim().replaceAll("/+$", "");
    }
}
