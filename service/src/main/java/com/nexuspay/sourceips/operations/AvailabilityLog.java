package com.nexuspay.sourceips.operations;

import com.nexuspay.sourceips.journal.MessageJournal.Direction;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** admi.004 availability events, sent by this operator or received from NexusPay. */
@Repository
public class AvailabilityLog {

    public record Event(Direction direction, String eventCode, String eventParam, String description, Instant eventTime, Instant recordedAt) { }

    private final JdbcClient jdbc;

    public AvailabilityLog(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void record(Direction direction, String code, String param, String description, Instant eventTime) {
        jdbc.sql("insert into availability_event (direction, event_code, event_param, event_desc, event_time) values (:d, :c, :p, :x, :t)")
                .param("d", direction.name()).param("c", code).param("p", param).param("x", description)
                .param("t", Timestamp.from(eventTime)).update();
    }

    public List<Event> recent() {
        return jdbc.sql("select direction, event_code, event_param, event_desc, event_time, created_at from availability_event order by id desc limit 100")
                .query((rs, i) -> new Event(Direction.valueOf(rs.getString(1)), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getTimestamp(5).toInstant(), rs.getTimestamp(6).toInstant()))
                .list();
    }
}
