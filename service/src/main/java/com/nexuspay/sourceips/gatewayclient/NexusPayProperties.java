package com.nexuspay.sourceips.gatewayclient;

import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * This operator's settings.
 *
 * @param operatorBic    this IPS operator's BIC-11: the sender ID in the Message IDs it issues
 * @param clearingSystem its clearing system code, set in {@code SttlmInf/ClrSys/Cd} of each pacs.008 it sends
 * @param gateway        the NexusPay source gateway
 * @param psps           each member PSP's base URL by BIC; NexusPay's answers are delivered to {@code <url>/iso20022/<message>}
 * @param settlement     when to chase a payment with no final status
 * @param sourceSap      the Source SAP, which reviews each payment before it goes to NexusPay (spec 11.4.2 steps 5-7)
 */
@ConfigurationProperties("nexuspay")
public record NexusPayProperties(@DefaultValue("SIPSDEFFXXX") String operatorBic,
                                 @DefaultValue("TIP") String clearingSystem,
                                 @DefaultValue Gateway gateway,
                                 Map<String, URI> psps,
                                 @DefaultValue Settlement settlement,
                                 @DefaultValue SourceSap sourceSap) {

    /**
     * @param baseUrl   e.g. https://gateway.nexuspay.example:8443
     * @param sslBundle Spring SSL bundle with this operator's client certificate (mutual TLS); empty for plain HTTP
     * @param timeout   connect and request timeout
     * @param retries   extra attempts on 429, 502, 503, 504 or no answer (every call is safe to repeat)
     */
    public record Gateway(@DefaultValue("http://localhost:8443") URI baseUrl, String sslBundle,
                          @DefaultValue("10s") Duration timeout, @DefaultValue("2") int retries) { }

    /**
     * @param statusRequestAfter    a payment with no final status this long after it was sent is chased with pacs.028
     * @param statusRequestInterval at most one pacs.028 per payment in this time
     * @param maxStatusRequests     then leave it to the operator (see /ops/settlement/legs)
     */
    public record Settlement(@DefaultValue("90s") Duration statusRequestAfter,
                             @DefaultValue("60s") Duration statusRequestInterval,
                             @DefaultValue("5") int maxStatusRequests) { }

    /**
     * @param bic     the Source SAP's BIC (it holds the FX providers' accounts)
     * @param url     its base URL; it reviews at {@code <url>/iso20022/pacs008} and is told the result at
     *                {@code <url>/iso20022/pacs002}. Empty: this operator accepts for it (the prototype's simulated SAP).
     * @param timeout how long the review may take before the payment is rejected (AB06)
     */
    public record SourceSap(@DefaultValue("SRCSDEFFXXX") String bic, String url, @DefaultValue("5s") Duration timeout) { }

    /** The PSP's base URL, matching the BIC without regard to case. */
    public Optional<URI> psp(String bic) {
        if (bic == null || psps == null) {
            return Optional.empty();
        }
        return psps.entrySet().stream().filter(e -> e.getKey().equalsIgnoreCase(bic)).map(Map.Entry::getValue).findFirst();
    }

    /** Every configured PSP's BIC. */
    public java.util.Set<String> pspBics() {
        return psps == null ? java.util.Set.of() : psps.keySet();
    }
}
