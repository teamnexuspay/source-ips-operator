package com.nexuspay.sourceips.translation;

import com.nexuspay.sourceips.iso20022.NexusMessage;
import java.io.ByteArrayInputStream;
import java.util.Optional;
import java.util.UUID;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

/**
 * The few fields this operator routes and correlates on, read from an XSD-valid message.
 *
 * @param message     which message it is
 * @param msgId       Message ID; for admi.002 (which has none) the rejected message's ID
 * @param uetr        the payment's UETR (pacs.008) or the original one (pacs.002, pacs.028)
 * @param ref         acmt.023 Verification ID, acmt.024 OrgnlId, pacs.002 OrgnlMsgId or admi.002 RltdRef
 * @param pspBic      the PSP it comes from (to NexusPay) or is for (from NexusPay), when the message names it
 */
public record MessageInfo(NexusMessage message, String msgId, UUID uetr, String ref, String pspBic) {

    public static MessageInfo read(NexusMessage message, byte[] xml) {
        Element root = parse(xml).getDocumentElement();
        return switch (message.messageName().substring(0, 8)) {
            case "acmt.023" -> new MessageInfo(message, text(root, "Assgnmt", "MsgId"), null,
                    text(root, "Vrfctn", "Id"), text(root, "Assgnr", "Agt", "FinInstnId", "BICFI"));
            case "acmt.024" -> new MessageInfo(message, text(root, "Assgnmt", "MsgId"), null,
                    text(root, "Rpt", "OrgnlId"), text(root, "Assgne", "Agt", "FinInstnId", "BICFI"));
            case "pacs.008" -> new MessageInfo(message, text(root, "GrpHdr", "MsgId"), uuid(text(root, "PmtId", "UETR")),
                    null, text(root, "InstgAgt", "FinInstnId", "BICFI"));
            case "pacs.028" -> new MessageInfo(message, text(root, "GrpHdr", "MsgId"), uuid(text(root, "TxInf", "OrgnlUETR")),
                    null, text(root, "InstgAgt", "FinInstnId", "BICFI"));
            case "pacs.002" -> new MessageInfo(message, text(root, "GrpHdr", "MsgId"), uuid(text(root, "TxInfAndSts", "OrgnlUETR")),
                    text(root, "OrgnlGrpInf", "OrgnlMsgId"), text(root, "InstdAgt", "FinInstnId", "BICFI"));
            case "admi.002" -> {
                String ref = text(root, "RltdRef", "Ref");
                yield new MessageInfo(message, ref, null, ref, null);
            }
            default -> throw new IllegalArgumentException("not routed here: " + message);
        };
    }

    /** pacs.002 status (ACCC, RJCT, BLCK, ...) and reason, for logging and settlement. */
    public static Optional<String> text(byte[] xml, String... path) {
        return Optional.ofNullable(text(parse(xml).getDocumentElement(), path));
    }

    private static Document parse(byte[] xml) {
        try {
            DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            f.setNamespaceAware(true);
            f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            return f.newDocumentBuilder().parse(new ByteArrayInputStream(xml));
        } catch (Exception e) {
            throw new IllegalArgumentException("not XML: " + e.getMessage(), e);
        }
    }

    /** The first element named {@code path[0]} anywhere, then each next name as a direct child. */
    private static String text(Element root, String... path) {
        NodeList first = root.getElementsByTagNameNS("*", path[0]);
        for (int i = 0; i < first.getLength(); i++) {
            Element e = (Element) first.item(i);
            for (int p = 1; p < path.length && e != null; p++) {
                e = child(e, path[p]);
            }
            if (e != null) {
                return e.getTextContent().trim();
            }
        }
        return null;
    }

    private static Element child(Element parent, String localName) {
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element e && localName.equals(e.getLocalName())) {
                return e;
            }
        }
        return null;
    }

    private static UUID uuid(String s) {
        try {
            return s == null ? null : UUID.fromString(s);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
