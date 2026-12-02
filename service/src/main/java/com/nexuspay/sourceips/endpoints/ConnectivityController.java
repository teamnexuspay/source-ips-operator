package com.nexuspay.sourceips.endpoints;

import com.nexuspay.sourceips.gatewayclient.NexusGatewayClient;
import java.net.URI;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** Connectivity checks, called by the PSPs and by NexusPay. */
@RestController
public class ConnectivityController {

    private final NexusGatewayClient nexus;

    public ConnectivityController(NexusGatewayClient nexus) {
        this.nexus = nexus;
    }

    @GetMapping("/")
    public ResponseEntity<Void> home() {
        return ResponseEntity.status(HttpStatus.FOUND)
                .location(URI.create("/swagger-ui/index.html"))
                .build();
    }

    /** 200 when this operator and NexusPay are both up; 503 (DEGRADED) when NexusPay does not answer. */
    @GetMapping("/v1/connectivity/heartbeat")
    public ResponseEntity<Map<String, String>> heartbeat() {
        boolean nexusUp;
        try {
            nexusUp = nexus.get("/v1/connectivity/heartbeat", Map.of()).ok();
        } catch (NexusGatewayClient.UnavailableException e) {
            nexusUp = false;
        }
        Map<String, String> body = new LinkedHashMap<>();
        body.put("status", nexusUp ? "UP" : "DEGRADED");
        body.put("nexus", nexusUp ? "UP" : "DOWN");
        body.put("time", Instant.now().truncatedTo(ChronoUnit.MILLIS).toString());
        return ResponseEntity.status(nexusUp ? 200 : 503).body(body);
    }

    /** Echoes the message back: proves the whole security chain up to here works. */
    @PostMapping("/v1/connectivity/health")
    public Map<String, Object> health(@RequestBody(required = false) Map<String, Object> request) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("message", request == null ? null : request.get("message"));
        body.put("time", Instant.now().truncatedTo(ChronoUnit.MILLIS).toString());
        return body;
    }
}
