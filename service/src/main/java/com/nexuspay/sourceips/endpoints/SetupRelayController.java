package com.nexuspay.sourceips.endpoints;

import com.nexuspay.sourceips.gatewayclient.NexusGatewayClient;
import jakarta.servlet.http.HttpServletRequest;
import java.util.HashMap;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * Payment setup for the PSPs: passed through to the NexusPay source gateway with the same path and query
 * (spec 11.7.1 lets the IPS operator relay these unchanged). Status, body, ETag and caching headers come back as they are.
 */
@RestController
public class SetupRelayController {

    private final NexusGatewayClient nexus;

    public SetupRelayController(NexusGatewayClient nexus) {
        this.nexus = nexus;
    }

    @GetMapping({"/v1/countries", "/v1/countries/**", "/v1/fin-insts/**", "/v1/quotes",
            "/v1/fees-and-amounts/**", "/v1/fee-formulas/**"})
    public ResponseEntity<byte[]> relay(HttpServletRequest request,
                                        @RequestHeader(value = "If-None-Match", required = false) String ifNoneMatch,
                                        @RequestHeader(value = NexusGatewayClient.TEST_MODE, required = false) String testMode) {
        String path = request.getRequestURI() + (request.getQueryString() == null ? "" : "?" + request.getQueryString());
        Map<String, String> headers = new HashMap<>();
        headers.put("If-None-Match", ifNoneMatch);
        headers.put(NexusGatewayClient.TEST_MODE, testMode);
        NexusGatewayClient.Response r = nexus.get(path, headers);
        ResponseEntity.BodyBuilder out = ResponseEntity.status(r.status());
        r.headers().forEach(out::header);
        return out.body(r.body());
    }
}
