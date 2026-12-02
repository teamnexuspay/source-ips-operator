package com.nexuspay.sourceips.endpoints;

import com.nexuspay.sourceips.gatewayclient.RequestMode;
import com.nexuspay.sourceips.iso20022.NexusMessage;
import com.nexuspay.sourceips.iso20022.ValidationResult;
import com.nexuspay.sourceips.iso20022.XsdValidator;
import com.nexuspay.sourceips.translation.MessageInfo;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;

/** Shared by the controllers: XSD checks and the 202 answer. */
@Component
public class IsoMessages {

    private final XsdValidator validator;

    public IsoMessages(XsdValidator validator) {
        this.validator = validator;
    }

    /** Checks the message against its Nexus XSD (400 TE001 otherwise) and reads its routing fields. */
    public MessageInfo check(NexusMessage expected, byte[] xml) {
        ValidationResult r = validator.validate(xml, expected);
        if (!r.valid()) {
            String first = r.errors().isEmpty() ? "not a " + expected.messageName() : r.errors().getFirst().toString();
            throw new ApiException(HttpStatus.BAD_REQUEST, "TE001", "INVALID_REQUEST",
                    expected.messageName() + " " + expected.direction().name().toLowerCase() + " fails its Nexus XSD: " + first);
        }
        return MessageInfo.read(expected, xml);
    }

    /** The spec's answer to an asynchronous message: received, the business answer comes later. */
    public static ResponseEntity<Object> accepted(String msgId, RequestMode mode) {
        ResponseEntity.BodyBuilder response = ResponseEntity.status(HttpStatus.ACCEPTED).contentType(MediaType.APPLICATION_JSON);
        if (mode.demoMode()) {
            response.header(com.nexuspay.sourceips.gatewayclient.NexusGatewayClient.DEMO_MODE, "true");
        } else if (mode.mockMode()) {
            response.header(com.nexuspay.sourceips.gatewayclient.NexusGatewayClient.TEST_MODE, "true");
        }
        return response.body(Map.of("status", "ACCEPTED_FOR_PROCESSING", "reference", msgId));
    }

}
