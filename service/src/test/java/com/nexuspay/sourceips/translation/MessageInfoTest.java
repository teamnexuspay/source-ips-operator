package com.nexuspay.sourceips.translation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.nexuspay.sourceips.iso20022.NexusMessage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The routing fields read from each message the operator handles (the worked example's samples). */
class MessageInfoTest {

    private static final UUID UETR = UUID.fromString("3f2b1c9e-7a4d-4e8b-9c1a-5d6e7f8a9b0c");

    private static MessageInfo read(NexusMessage m, String file) throws Exception {
        return MessageInfo.read(m, Files.readAllBytes(Path.of("../contracts/samples", file)));
    }

    @Test
    void acmt023() throws Exception {
        MessageInfo i = read(NexusMessage.ACMT_023_INBOUND, "acmt.023.001.04_inbound.xml");
        assertEquals("20261128NXAC23100000001SIPSDEFFXXXX", i.msgId());
        assertEquals("20261128SIPSDEFFXXXSRCPDEFFXXX00001", i.ref());
        assertEquals("SRCPDEFFXXX", i.pspBic());
    }

    @Test
    void acmt024() throws Exception {
        MessageInfo i = read(NexusMessage.ACMT_024_OUTBOUND, "acmt.024.001.04_outbound.xml");
        assertEquals("20261128SIPSDEFFXXXSRCPDEFFXXX00001", i.ref());
        assertEquals("SRCPDEFFXXX", i.pspBic());
    }

    @Test
    void pacs008() throws Exception {
        MessageInfo i = read(NexusMessage.PACS_008_INBOUND, "pacs.008.001.13_inbound.xml");
        assertEquals("20261128NXPS08100000001SIPSDEFFXXXX", i.msgId());
        assertEquals(UETR, i.uetr());
        assertEquals("SRCPDEFFXXX", i.pspBic());
    }

    @Test
    void pacs028() throws Exception {
        MessageInfo i = read(NexusMessage.PACS_028_INBOUND, "pacs.028.001.06_inbound.xml");
        assertEquals(UETR, i.uetr());
    }

    @Test
    void pacs002() throws Exception {
        MessageInfo i = read(NexusMessage.PACS_002_OUTBOUND, "pacs.002.001.15_outbound.xml");
        assertEquals(UETR, i.uetr());
        assertEquals("20261128NXPS08100000001SIPSDEFFXXXX", i.ref());
        assertEquals("SRCPDEFFXXX", i.pspBic());
    }

    @Test
    void admiMessages() throws Exception {
        MessageInfo a2 = read(NexusMessage.ADMI_002_OUTBOUND, "admi.002.001.01_outbound.xml");
        assertEquals(a2.ref(), a2.msgId());
        MessageInfo a4 = read(NexusMessage.ADMI_004_OUTBOUND, "admi.004.001.02_outbound.xml");
        assertTrue(a4.msgId().startsWith("A4") && a4.msgId().length() == 34);
        assertEquals("PDDN", a4.ref());
        assertEquals(a4.msgId(), read(NexusMessage.ADMI_004_OUTBOUND, "admi.004.001.02_outbound.xml").msgId(), "same content, same ID");
    }

    @Test
    void camt054() throws Exception {
        MessageInfo i = read(NexusMessage.CAMT_054_OUTBOUND, "camt.054.001.13_outbound.xml");
        assertEquals("20261128NXCA54100000001NXGWSGSGXXXX", i.msgId());
    }
}
