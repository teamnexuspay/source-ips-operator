package com.nexuspay.sourceips.translation;

import com.nexuspay.sourceips.gatewayclient.NexusPayProperties;
import com.nexuspay.sourceips.iso20022.MessageIds;
import com.nexuspay.sourceips.iso20022.NexusMessage;
import com.nexuspay.sourceips.iso20022.NexusTime;
import com.nexuspay.sourceips.iso20022.ValidationResult;
import com.nexuspay.sourceips.iso20022.XsdValidator;
import com.nexuspay.sourceips.journal.MessageSequence;
import java.time.Clock;
import org.springframework.stereotype.Component;

/**
 * Makes a PSP's message this operator's own before it goes to NexusPay (README 5):
 * <ul>
 *   <li>the Message ID must carry this operator's BIC; a PSP's own ID is replaced with a new one (same type and
 *       purpose) and the pair is journaled, so NexusPay's answers can be mapped back;</li>
 *   <li>pacs.008: {@code AccptncDtTm} is set to the time this operator accepted it (it starts the 60-second window) and
 *       {@code ClrSys/Cd} to this IPS's clearing system.</li>
 * </ul>
 * The domestic scheme is ISO 20022 already, so there is nothing else to translate; a PSP's pacs.008 must carry its
 * UETR (the Nexus XSD requires one).
 */
@Component
public class OutboundTranslator {

    /** The message as sent, and its Message ID. */
    public record Prepared(byte[] xml, String msgId) { }

    private final NexusPayProperties properties;
    private final MessageSequence sequence;
    private final XsdValidator validator;
    private final Clock clock;

    public OutboundTranslator(NexusPayProperties properties, MessageSequence sequence, XsdValidator validator, Clock clock) {
        this.properties = properties;
        this.sequence = sequence;
        this.validator = validator;
        this.clock = clock;
    }

    public Prepared prepare(NexusMessage message, byte[] xml) {
        XmlDoc d = XmlDoc.parse(xml);
        String[] idPath = message.messageName().startsWith("acmt") ? new String[] {"Assgnmt", "MsgId"} : new String[] {"GrpHdr", "MsgId"};
        String id = d.text(idPath);
        MessageIds.Parts parts = MessageIds.parse(id);
        boolean changed = false;
        if (parts == null || !parts.senderId().equals(properties.operatorBic())) {
            MessageIds.Purpose purpose = parts != null && parts.purpose() == '2'
                    ? MessageIds.Purpose.ACCOUNT_VERIFICATION : MessageIds.Purpose.DEFAULT;
            id = MessageIds.build(clock, message, purpose, sequence.next(), properties.operatorBic());
            d.set(id, idPath);
            changed = true;
        }
        if (message == NexusMessage.PACS_008_INBOUND) {
            changed |= d.set(NexusTime.format(clock.instant()), "AddtlDtTm", "AccptncDtTm");
            changed |= d.set(properties.clearingSystem(), "SttlmInf", "ClrSys", "Cd");
        }
        if (!changed) {
            return new Prepared(xml, id);
        }
        byte[] out = d.bytes();
        ValidationResult r = validator.validate(out, message);
        if (!r.valid()) {
            throw new IllegalStateException(message + " invalid after translation: " + r.errors());
        }
        return new Prepared(out, id);
    }

    /** NexusPay's answer with this operator's Message ID replaced by the PSP's own, where it reissued one. */
    public byte[] mapBack(NexusMessage message, byte[] xml, String pspMsgId, String... refPath) {
        XmlDoc d = XmlDoc.parse(xml);
        if (!d.set(pspMsgId, refPath)) {
            return xml;
        }
        byte[] out = d.bytes();
        return validator.validate(out, message).valid() ? out : xml;
    }
}
