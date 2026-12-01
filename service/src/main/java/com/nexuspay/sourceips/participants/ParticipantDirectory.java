package com.nexuspay.sourceips.participants;

import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** This IPS's participants (its PSPs and SAPs), shared with Nexus through onboarding (README 3.7). */
@Repository
public class ParticipantDirectory {

    public record Participant(String bic, String name, String role, String lei, boolean active) { }

    private final JdbcClient jdbc;

    public ParticipantDirectory(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public List<Participant> all() {
        return jdbc.sql("select bic, name, role, lei, active from participant order by role, bic")
                .query((rs, i) -> new Participant(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getBoolean(5)))
                .list();
    }

    /** True for an active PSP of this IPS. */
    public boolean isActivePsp(String bic) {
        return bic != null && jdbc.sql("select count(*) from participant where bic = :b and role = 'PSP' and active")
                .param("b", bic.toUpperCase()).query(Integer.class).single() > 0;
    }
}
