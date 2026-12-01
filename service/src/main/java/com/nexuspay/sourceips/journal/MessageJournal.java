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
    public record Original(String messageName, String msgId, String pspBic, boolean demoMode) { }

    private final JdbcClient jdbc;

    public MessageJournal(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Records a message; false if this direction already has one with the same name and Message ID (a duplicate). */
    public boolean record(Direction direction, MessageInfo m, String pspBic, boolean demoMode, byte[] xml) {
        return insert(direction, m, m.msgId(), null, pspBic, demoMode, xml);
    }

    /** Records a message sent on to NexusPay under {@code sentMsgId}; the PSP's own ID is kept to map answers back. */
    public boolean recordSent(MessageInfo m, String sentMsgId, String pspBic, boolean demoMode, byte[] xml) {
        return insert(Direction.SENT, m, sentMsgId, sentMsgId.equals(m.msgId()) ? null : m.msgId(), pspBic, demoMode, xml);
    }

    private boolean insert(Direction direction, MessageInfo m, String msgId, String pspMsgId, String pspBic, boolean demoMode, byte[] xml) {
        return jdbc.sql("""
                insert into message_log (direction, message_name, msg_id, uetr, ref, psp_bic, demo_mode, psp_msg_id, xml)
                values (:direction, :name, :msgId, :uetr, :ref, :psp, :demoMode, :pspMsgId, :xml)
                on conflict do nothing""")
                .param("direction", direction.name())
                .param("name", m.message().messageName())
                .param("msgId", msgId)
                .param("uetr", new SqlParameterValue(Types.OTHER, m.uetr()))
                .param("ref", m.ref())
                .param("psp", pspBic)
                .param("demoMode", demoMode)
                .param("pspMsgId", pspMsgId)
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
        return uetr == null ? Optional.empty()
                : find("message_name = :name and uetr = :key", Map.of("name", "pacs.008.001.13", "key", new SqlParameterValue(Types.OTHER, uetr)));
    }

    /** The PSP's message with this Message ID: its own, or the one this operator sent it on under. */
    public Optional<Original> byMsgId(String msgId) {
        return msgId == null ? Optional.empty()
                : find("(msg_id = :key or msg_id = (select s.psp_msg_id from message_log s where s.direction = 'SENT' and s.msg_id = :key limit 1))",
                        Map.of("key", msgId));
    }

    /** The PSP's own Message ID for one this operator sent to NexusPay in its place, if it reissued it. */
    public Optional<String> pspMsgIdFor(String sentMsgId) {
        if (sentMsgId == null) {
            return Optional.empty();
        }
        return jdbc.sql("select psp_msg_id from message_log where direction = 'SENT' and msg_id = :id and psp_msg_id is not null limit 1")
                .param("id", sentMsgId).query(String.class).optional();
    }

    /** How many messages with this name and Message ID were recorded in this direction (for checks and tests). */
    public int count(Direction direction, String messageName, String msgId) {
        return jdbc.sql("select count(*) from message_log where direction = :d and message_name = :n and msg_id = :id")
                .param("d", direction.name()).param("n", messageName).param("id", msgId).query(Integer.class).single();
    }

    private Optional<Original> find(String where, Map<String, Object> params) {
        return jdbc.sql("select message_name, msg_id, psp_bic, demo_mode from message_log"
                        + " where direction = 'RECEIVED' and psp_bic is not null and " + where + " order by id limit 1")
                .params(params)
                .query((rs, i) -> new Original(rs.getString(1), rs.getString(2), rs.getString(3), rs.getBoolean(4)))
                .optional();
    }
}
