package com.nexuspay.sourceips.translation;

import com.nexuspay.sourceips.iso20022.NexusMessage;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

/**
 * The few fields this operator routes and correlates on, read from an XSD-valid message.
 *
 * @param message the message
 * @param msgId   Message ID; admi.002 has none (its rejected message's ID is used) and admi.004 none either
 *                ({@code A4} + a content hash, so a retried delivery is recognised)
 * @param uetr    the payment's UETR (pacs.008) or the original one (pacs.002, pacs.028)
 * @param ref     acmt.023 Verification ID, acmt.024 OrgnlId, pacs.002 OrgnlMsgId or admi.002 RltdRef
 * @param pspBic  the PSP it comes from (to NexusPay) or is for (from NexusPay), when the message names it
 */
public record MessageInfo(NexusMessage message, String msgId, UUID uetr, String ref, String pspBic) {

    public static MessageInfo read(NexusMessage message, byte[] xml) {
        XmlDoc d = XmlDoc.parse(xml);
        return switch (message.messageName().substring(0, 8)) {
            case "acmt.023" -> new MessageInfo(message, d.text("Assgnmt", "MsgId"), null,
                    d.text("Vrfctn", "Id"), d.text("Assgnr", "Agt", "FinInstnId", "BICFI"));
            case "acmt.024" -> new MessageInfo(message, d.text("Assgnmt", "MsgId"), null,
                    d.text("Rpt", "OrgnlId"), d.text("Assgne", "Agt", "FinInstnId", "BICFI"));
            case "pacs.008" -> new MessageInfo(message, d.text("GrpHdr", "MsgId"), uuid(d.text("PmtId", "UETR")),
                    null, d.text("InstgAgt", "FinInstnId", "BICFI"));
            case "pacs.028" -> new MessageInfo(message, d.text("GrpHdr", "MsgId"), uuid(d.text("TxInf", "OrgnlUETR")),
                    null, d.text("InstgAgt", "FinInstnId", "BICFI"));
            case "pacs.002" -> new MessageInfo(message, d.text("GrpHdr", "MsgId"), uuid(d.text("TxInfAndSts", "OrgnlUETR")),
                    d.text("OrgnlGrpInf", "OrgnlMsgId"), d.text("InstdAgt", "FinInstnId", "BICFI"));
            case "camt.054" -> new MessageInfo(message, d.text("GrpHdr", "MsgId"), null, d.text("Ntfctn", "Id"), null);
            case "admi.002" -> {
                String ref = d.text("RltdRef", "Ref");
                yield new MessageInfo(message, ref, null, ref, null);
            }
            case "admi.004" -> new MessageInfo(message, "A4" + hash(xml), null, d.text("EvtInf", "EvtCd"), null);
            default -> throw new IllegalArgumentException("not routed here: " + message);
        };
    }

    /** A field of a message, e.g. {@code text(xml, "TxInfAndSts", "TxSts")}. */
    public static Optional<String> text(byte[] xml, String... path) {
        return Optional.ofNullable(XmlDoc.parse(xml).text(path));
    }

    /** The same fields with another Message ID (the one this operator sent it under). */
    public MessageInfo withMsgId(String id) {
        return new MessageInfo(message, id, uetr, ref, pspBic);
    }

    private static String hash(byte[] xml) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(xml)).substring(0, 32).toUpperCase();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static UUID uuid(String s) {
        try {
            return s == null ? null : UUID.fromString(s);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** UTF-8 text of a message, for logs and the journal. */
    public static String string(byte[] xml) {
        return new String(xml, StandardCharsets.UTF_8);
    }
}
