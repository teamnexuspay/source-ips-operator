package com.nexuspay.sourceips.gatewayclient;

import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Where NexusPay and this operator's PSPs are.
 *
 * @param gateway the NexusPay source gateway
 * @param psps    each member PSP's base URL by BIC; NexusPay's answers are delivered to {@code <url>/iso20022/<message>}
 */
@ConfigurationProperties("nexuspay")
public record NexusPayProperties(@DefaultValue Gateway gateway, Map<String, URI> psps) {

    /**
     * @param baseUrl   e.g. https://gateway.nexuspay.example:8443
     * @param sslBundle Spring SSL bundle with this operator's client certificate (mutual TLS); empty for plain HTTP
     * @param timeout   connect and request timeout
     */
    public record Gateway(@DefaultValue("http://localhost:8443") URI baseUrl, String sslBundle,
                          @DefaultValue("10s") Duration timeout) { }

    /** The PSP's base URL, matching the BIC without regard to case. */
    public Optional<URI> psp(String bic) {
        if (bic == null || psps == null) {
            return Optional.empty();
        }
        return psps.entrySet().stream().filter(e -> e.getKey().equalsIgnoreCase(bic)).map(Map.Entry::getValue).findFirst();
    }
}
