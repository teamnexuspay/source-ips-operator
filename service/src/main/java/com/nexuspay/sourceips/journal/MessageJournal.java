package com.nexuspay.sourceips.journal;

import com.nexuspay.sourceips.translation.MessageInfo;
import java.nio.charset.StandardCharsets;
import java.sql.Types;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.SqlParameterValue;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** The message_log table: every message received or sent, and how to route NexusPay's answers back. */
@Repository
public class MessageJournal {

    public enum Direction { SENT, RECEIVED }

    /** A message from a PSP that a later answer belongs to. */
    public record Original(String messageName, String msgId, String pspBic, boolean testMode) { }

    private final JdbcClient jdbc;

    public MessageJournal(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Records a message; false if this direction already has one with the same name and Message ID (a duplicate). */
    public boolean record(Direction direction, MessageInfo m, String pspBic, boolean testMode, byte[] xml) {
        return jdbc.sql("""
                insert into message_log (direction, message_name, msg_id, uetr, ref, psp_bic, test_mode, xml)
                values (:direction, :name, :msgId, :uetr, :ref, :psp, :testMode, :xml)
                on conflict do nothing""")
                .param("direction", direction.name())
                .param("name", m.message().messageName())
                .param("msgId", m.msgId())
                .param("uetr", new SqlParameterValue(Types.OTHER, m.uetr()))
                .param("ref", m.ref())
                .param("psp", pspBic)
                .param("testMode", testMode)
                .param("xml", new String(xml, StandardCharsets.UTF_8))
                .update() == 1;
    }

    /** Takes back a received message NexusPay refused, so the PSP can correct it and send it again. */
    public void forget(Direction direction, MessageInfo m) {
        jdbc.sql("delete from message_log where direction = :d and message_name = :n and msg_id = :id")
                .param("d", direction.name()).param("n", m.message().messageName()).param("id", m.msgId()).update();
    }

    /** The PSP's acmt.023 with this Verification ID. */
    public Optional<Original> lookupByRef(String messageName, String ref) {
        return ref == null ? Optional.empty() : find("message_name = :name and ref = :key", Map.of("name", messageName, "key", ref));
    }

    /** The PSP's pacs.008 for this payment. */
    public Optional<Original> paymentByUetr(UUID uetr) {
        return uetr == null ? Optional.empty() : find("message_name = :name and uetr = :key", Map.of("name", "pacs.008.001.13", "key", new SqlParameterValue(Types.OTHER, uetr)));
    }

    /** Any message the PSP sent with this Message ID. */
    public Optional<Original> byMsgId(String msgId) {
        return msgId == null ? Optional.empty() : find("msg_id = :key", Map.of("key", msgId));
    }

    private Optional<Original> find(String where, Map<String, Object> params) {
        return jdbc.sql("select message_name, msg_id, psp_bic, test_mode from message_log"
                        + " where direction = 'RECEIVED' and psp_bic is not null and " + where + " order by id limit 1")
                .params(params)
                .query((rs, i) -> new Original(rs.getString(1), rs.getString(2), rs.getString(3), rs.getBoolean(4)))
                .optional();
    }
}
