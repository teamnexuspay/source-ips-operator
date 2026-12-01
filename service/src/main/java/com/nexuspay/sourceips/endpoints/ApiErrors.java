package com.nexuspay.sourceips.endpoints;

import com.nexuspay.sourceips.gatewayclient.NexusGatewayClient;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Errors as the spec's ErrorApiResponse: statusCode RJCT, a reason code, a name and a description without personal data. */
@RestControllerAdvice
public class ApiErrors {

    /** The spec's ErrorApiResponse. */
    public record ErrorApiResponse(String statusCode, String reasonCode, String name, String description) { }

    @ExceptionHandler(ApiException.class)
    ResponseEntity<ErrorApiResponse> api(ApiException e) {
        return ResponseEntity.status(e.status()).body(new ErrorApiResponse("RJCT", e.reasonCode(), e.name(), e.getMessage()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<ErrorApiResponse> badRequest(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(new ErrorApiResponse("RJCT", "TE001", "INVALID_REQUEST", e.getMessage()));
    }

    @ExceptionHandler(NexusGatewayClient.UnavailableException.class)
    ResponseEntity<ErrorApiResponse> unavailable(NexusGatewayClient.UnavailableException e) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).header("Retry-After", "5")
                .body(new ErrorApiResponse("RJCT", "TE002", "NEXUS_UNAVAILABLE", "NexusPay did not answer; retry with the same Message ID"));
    }
}
