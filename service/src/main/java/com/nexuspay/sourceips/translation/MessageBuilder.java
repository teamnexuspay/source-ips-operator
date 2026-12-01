package com.nexuspay.sourceips.translation;

import com.nexuspay.sourceips.gatewayclient.NexusPayProperties;
import com.nexuspay.sourceips.iso20022.MessageIds;
import com.nexuspay.sourceips.iso20022.NexusMessage;
import com.nexuspay.sourceips.iso20022.NexusTime;
import com.nexuspay.sourceips.iso20022.ValidationResult;
import com.nexuspay.sourceips.iso20022.XsdValidator;
import com.nexuspay.sourceips.journal.MessageSequence;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** The messages this operator writes itself; each is checked against its Nexus XSD before it is used. */
@Component
public class MessageBuilder {

    private final NexusPayProperties properties;
    private final MessageSequence sequence;
    private final XsdValidator validator;
    private final Clock clock;

    public MessageBuilder(NexusPayProperties properties, MessageSequence sequence, XsdValidator validator, Clock clock) {
        this.properties = properties;
        this.sequence = sequence;
        this.validator = validator;
        this.clock = clock;
    }

    /** pacs.002 RJCT to a PSP for a payment this operator refused before NexusPay (e.g. AM04 insufficient funds). */
    public byte[] pacs002Reject(String orgnlMsgId, String orgnlCreDtTm, String endToEndId, UUID uetr, String reason, String pspBic) {
        String id = MessageIds.build(clock, NexusMessage.PACS_002_OUTBOUND, MessageIds.Purpose.DEFAULT, sequence.next(), properties.operatorBic());
        String xml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <Document xmlns="urn:iso:std:iso:20022:tech:xsd:pacs.002.001.15">
                  <FIToFIPmtStsRpt>
                    <GrpHdr>
                      <MsgId>%s</MsgId>
                      <CreDtTm>%s</CreDtTm>
                    </GrpHdr>
                    <TxInfAndSts>
                      <OrgnlGrpInf>
                        <OrgnlMsgId>%s</OrgnlMsgId>
                        <OrgnlMsgNmId>pacs.008.001.13</OrgnlMsgNmId>%s
                      </OrgnlGrpInf>
                      <OrgnlEndToEndId>%s</OrgnlEndToEndId>
                      <OrgnlUETR>%s</OrgnlUETR>
                      <TxSts>RJCT</TxSts>
                      <StsRsnInf>
                        <Rsn>
                          <Cd>%s</Cd>
                        </Rsn>
                      </StsRsnInf>
                      <InstgAgt>
                        <FinInstnId>
                          <BICFI>%s</BICFI>
                        </FinInstnId>
                      </InstgAgt>
                      <InstdAgt>
                        <FinInstnId>
                          <BICFI>%s</BICFI>
                        </FinInstnId>
                      </InstdAgt>
                    </TxInfAndSts>
                  </FIToFIPmtStsRpt>
                </Document>
                """.formatted(id, now(), XmlDoc.escape(orgnlMsgId),
                orgnlCreDtTm == null ? "" : "\n          <OrgnlCreDtTm>" + XmlDoc.escape(orgnlCreDtTm) + "</OrgnlCreDtTm>",
                XmlDoc.escape(endToEndId), uetr, reason, properties.operatorBic(), XmlDoc.escape(pspBic));
        return checked(NexusMessage.PACS_002_OUTBOUND, xml);
    }

    /** pacs.028 to NexusPay: the status of a payment with no final status yet. */
    public byte[] pacs028(UUID uetr) {
        String id = MessageIds.build(clock, NexusMessage.PACS_028_INBOUND, MessageIds.Purpose.DEFAULT, sequence.next(), properties.operatorBic());
        String xml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <Document xmlns="urn:iso:std:iso:20022:tech:xsd:pacs.028.001.06">
                  <FIToFIPmtStsReq>
                    <GrpHdr>
                      <MsgId>%s</MsgId>
                      <CreDtTm>%s</CreDtTm>
                    </GrpHdr>
                    <TxInf>
                      <OrgnlUETR>%s</OrgnlUETR>
                    </TxInf>
                  </FIToFIPmtStsReq>
                </Document>
                """.formatted(id, now(), uetr);
        return checked(NexusMessage.PACS_028_INBOUND, xml);
    }

    /** admi.002 to NexusPay: a message it delivered that this operator cannot correlate (AG09) or process (DS28). */
    public byte[] admi002(String relatedMsgId, String reason, String description) {
        String xml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <Document xmlns="urn:iso:std:iso:20022:tech:xsd:admi.002.001.01">
                  <admi.002.001.01>
                    <RltdRef>
                      <Ref>%s</Ref>
                    </RltdRef>
                    <Rsn>
                      <RjctgPtyRsn>%s</RjctgPtyRsn>
                      <RjctnDtTm>%s</RjctnDtTm>
                      <RsnDesc>%s</RsnDesc>
                    </Rsn>
                  </admi.002.001.01>
                </Document>
                """.formatted(XmlDoc.escape(relatedMsgId), reason, now(), XmlDoc.escape(truncate(description, 105)));
        return checked(NexusMessage.ADMI_002_INBOUND, xml);
    }

    /**
     * admi.004 to NexusPay: this IPS's availability. {@code PIDN} and {@code SIDN} carry
     * {@code EXPECTED_DURATION=PT<n>H}; {@code UIDN}, {@code EIDN} and {@code CIDN} need no duration.
     */
    public byte[] admi004(String eventCode, Instant eventTime, Integer expectedHours, String description) {
        String param = expectedHours == null ? "" : "\n      <EvtParam>EXPECTED_DURATION=PT" + expectedHours + "H</EvtParam>";
        String desc = description == null || description.isBlank() ? "" : "\n      <EvtDesc>" + XmlDoc.escape(truncate(description, 1000)) + "</EvtDesc>";
        String xml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <Document xmlns="urn:iso:std:iso:20022:tech:xsd:admi.004.001.02">
                  <SysEvtNtfctn>
                    <EvtInf>
                      <EvtCd>%s</EvtCd>%s%s
                      <EvtTm>%s</EvtTm>
                    </EvtInf>
                  </SysEvtNtfctn>
                </Document>
                """.formatted(eventCode, param, desc, NexusTime.format(eventTime));
        return checked(NexusMessage.ADMI_004_INBOUND, xml);
    }

    private String now() {
        return NexusTime.format(clock.instant());
    }

    private static String truncate(String s, int max) {
        return s == null ? "" : s.length() <= max ? s : s.substring(0, max);
    }

    private byte[] checked(NexusMessage message, String xml) {
        byte[] bytes = xml.getBytes(StandardCharsets.UTF_8);
        ValidationResult r = validator.validate(bytes, message);
        if (!r.valid()) {
            throw new IllegalStateException(message + " built invalid: " + r.errors());
        }
        return bytes;
    }
}
