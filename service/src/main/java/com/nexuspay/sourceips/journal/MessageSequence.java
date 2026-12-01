package com.nexuspay.sourceips.journal;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** The 8-digit sequence in the Message IDs this operator issues. */
@Component
public class MessageSequence {

    private final JdbcClient jdbc;

    public MessageSequence(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public long next() {
        return jdbc.sql("select nextval('message_seq')").query(Long.class).single() % 100_000_000L;
    }
}
