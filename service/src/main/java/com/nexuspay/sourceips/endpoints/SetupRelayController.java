package com.nexuspay.sourceips.endpoints;

import com.nexuspay.sourceips.gatewayclient.NexusGatewayClient;
import com.nexuspay.sourceips.gatewayclient.RequestMode;
import jakarta.servlet.http.HttpServletRequest;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * Payment setup for the PSPs: passed through to the NexusPay source gateway with the same path and query
 * (spec 11.7.1 lets the IPS operator relay these unchanged). Status, body, ETag and caching headers come back as they
 * are; reference data is cached (see {@link SetupCache}) and a matching If-None-Match is answered 304 from the cache.
 */
@RestController
public class SetupRelayController {

    private final NexusGatewayClient nexus;
    private final SetupCache cache;

    public SetupRelayController(NexusGatewayClient nexus, SetupCache cache) {
        this.nexus = nexus;
        this.cache = cache;
    }

    @GetMapping({"/v1/countries", "/v1/countries/**", "/v1/fin-insts/**", "/v1/quotes",
            "/v1/fees-and-amounts/**", "/v1/fee-formulas/**"})
    public ResponseEntity<byte[]> relay(HttpServletRequest request,
                                        @RequestHeader(value = "If-None-Match", required = false) String ifNoneMatch,
                                        @RequestHeader(value = NexusGatewayClient.DEMO_MODE, required = false) String demoMode,
                                        @RequestHeader(value = NexusGatewayClient.TEST_MODE, required = false) String testMode) {
        String path = request.getRequestURI() + (request.getQueryString() == null ? "" : "?" + request.getQueryString());
        RequestMode mode = RequestMode.fromHeaders(testMode, demoMode);
        boolean cacheable = mode == RequestMode.LIVE && SetupCache.cacheable(path);
        Optional<NexusGatewayClient.Response> cached = cacheable ? cache.get(path) : Optional.empty();
        if (cached.isPresent()) {
            NexusGatewayClient.Response r = cached.get();
            Optional<String> etag = r.header("etag");
            if (ifNoneMatch != null && etag.isPresent() && etag.get().equals(ifNoneMatch)) {
                return ResponseEntity.status(304).eTag(etag.get()).build();
            }
            return answer(r);
        }
        Map<String, String> headers = new HashMap<>();
        headers.put("If-None-Match", ifNoneMatch);
        if (mode.demoMode()) {
            headers.put(NexusGatewayClient.DEMO_MODE, "true");
        } else if (mode.mockMode()) {
            headers.put(NexusGatewayClient.TEST_MODE, "true");
        }
        NexusGatewayClient.Response r = nexus.get(path, headers);
        if (cacheable) {
            cache.put(path, r);
        }
        return answer(r);
    }

    private static ResponseEntity<byte[]> answer(NexusGatewayClient.Response r) {
        ResponseEntity.BodyBuilder out = ResponseEntity.status(r.status());
        r.headers().forEach(out::header);
        return out.body(r.body());
    }
}
